use super::*;
use js_sys::Array;
use web_sys::{Blob, BlobPropertyBag, HtmlAnchorElement, ReferrerPolicy, Url};

const ROUTE: &str = "/ui/blob/read";
const CAPABILITY: &str = "owner-post-v1";
const BAD: ClientError = ClientError::ProtocolMismatch;
const STALE: ClientError = ClientError::PairingChanged;

pub(super) struct PreparedImage {
    target: StoredImageTarget,
    bytes: Vec<u8>,
}
impl Drop for PreparedImage {
    fn drop(&mut self) { self.bytes.fill(0); }
}

struct AbortOnDrop(AbortController);
impl Drop for AbortOnDrop {
    fn drop(&mut self) { self.0.abort(); }
}

impl BrowserClient {
    fn owns_stored_image(&self, target: &StoredImageTarget, socket: &WebSocket) -> bool {
        if self.exact_origin().is_err() || !self.valid_lease() ||
            !current_socket(&self.shared, socket) || socket.ready_state() != WebSocket::OPEN
        { return false; }
        let s = self.shared.state.borrow();
        s.status.phase == ConnectionPhase::Connected && s.status.reason.is_none()
            && s.active.as_ref().is_some_and(|a| a.image_targets.contains(target))
    }

    pub(super) async fn read_stored_image(&self, target: StoredImageTarget) -> Result<(), ClientError> {
        if self.shared.stored_read_busy.replace(true) { return Err(ClientError::Busy); }
        let _busy = Busy(&self.shared.stored_read_busy);
        let socket = self.online()?;
        let origin = self.exact_origin()?;
        let url = format!("{origin}{ROUTE}");
        let window = self.shared.window.as_ref().ok_or(ClientError::SameOriginRequired)?;
        let proof = self.current_proof().ok_or(STALE)?;
        let current = || self.owns_stored_image(&target, &socket) &&
            self.current_proof().as_deref() == Some(proof.as_str());
        if !current() { return Err(STALE); }
        self.shared.state.borrow_mut().active.as_mut().ok_or(STALE)?.prepared_image = None;
        let aborter = AbortOnDrop(AbortController::new().map_err(|_| ClientError::CoreUnavailable)?);
        let signal = aborter.0.signal();
        let request_timeout = aborter.0.clone();
        let _deadline = timer(window, 20_000, false, move || request_timeout.abort())?;
        // Discovery is only attempted during a deliberate read. No IDs or credentials on OPTIONS.
        let probe = exchange(window, &url, "OPTIONS", None, &signal).await?;
        if !current() { return Err(STALE); }
        if probe.status() != 204 || header(&probe, "x-vade-blob-read")? != CAPABILITY {
            return Err(ClientError::Unsupported);
        }
        let body = json!({"file_id": target.id(), "variant": "stored"}).to_string();
        let response = exchange(window, &url, "POST", Some((&proof, &body)), &signal).await?;
        if !current() { return Err(STALE); }
        let length = target.size();
        match response.status() {
            404 | 410 => return Err(ClientError::NotFound),
            401 | 403 => return Err(ClientError::PermissionDenied),
            200 => {}
            _ => return Err(ClientError::CoreUnavailable),
        }
        if header(&response, "x-vade-blob-read")? != CAPABILITY
            || header(&response, "x-vade-file-id")? != target.id()
            || header(&response, "x-vade-blob-variant")? != "stored"
            || header(&response, "x-content-type-options")? != "nosniff"
            || header(&response, "cross-origin-resource-policy")? != "same-origin"
            || header(&response, "content-range")? != ""
            || header(&response, "content-encoding")? != ""
            || !header(&response, "cache-control")?.eq_ignore_ascii_case("private, no-store")
            || header(&response, "content-type")? != target.mime()
            || header(&response, "content-length")? != length.to_string()
            || header(&response, "etag")? != format!("\"sha256:{}\"", target.digest())
        { return Err(BAD); }
        let reader = response.body().ok_or(BAD)?.get_reader().dyn_into::<ReadableStreamDefaultReader>().map_err(|_| BAD)?;
        let mut prepared = PreparedImage { target: target.clone(), bytes: Vec::with_capacity(length) };
        let result = async {
            loop {
                if !current() { return Err(STALE); }
                let chunk = JsFuture::from(reader.read()).await.map_err(|_| if signal.aborted() { ClientError::Timeout } else { BAD })?;
                if !current() { return Err(STALE); }
                match Reflect::get(&chunk, &"done".into()).ok().and_then(|d| d.as_bool()) {
                    Some(true) => break,
                    Some(false) => {}
                    None => return Err(BAD),
                }
                let bytes = Reflect::get(&chunk, &"value".into()).map_err(|_| BAD)?
                    .dyn_into::<Uint8Array>().map_err(|_| BAD)?;
                if bytes.length() as usize > length - prepared.bytes.len() { return Err(BAD); }
                prepared.bytes.extend(bytes.to_vec());
            }
            if prepared.bytes.len() != length || !known_image_container(target.mime(), &prepared.bytes) { return Err(BAD); }
            let crypto = window.crypto().map_err(|_| ClientError::Unsupported)?.subtle();
            let raw = Uint8Array::from(prepared.bytes.as_slice());
            let digest = JsFuture::from(crypto.digest_with_str_and_buffer_source("SHA-256", raw.as_ref()).map_err(|_| BAD)?)
                .await.map_err(|_| BAD)?;
            raw.fill(0, 0, raw.length());
            let digest = Uint8Array::new(&digest).to_vec();
            if digest.len() != 32 || hex(&digest) != target.digest() { return Err(BAD); }
            if !current() { return Err(STALE); }
            Ok(())
        }.await;
        reader.release_lock();
        result?;
        self.shared.state.borrow_mut().active.as_mut().ok_or(STALE)?.prepared_image = Some(prepared);
        Ok(())
    }

    pub(super) fn request_stored_image_save(&self, target: &StoredImageTarget) -> Result<(), ClientError> {
        let socket = self.online()?;
        if !self.owns_stored_image(target, &socket) { return Err(STALE); }
        let window = self.shared.window.as_ref().ok_or(ClientError::SameOriginRequired)?;
        if !window.navigator().user_activation().is_active() { return Err(ClientError::PermissionDenied); }
        let prepared = {
            let mut state = self.shared.state.borrow_mut();
            let active = state.active.as_mut().ok_or(STALE)?;
            if active.prepared_image.as_ref().is_none_or(|p| &p.target != target) {
                return Err(ClientError::NotFound);
            }
            active.prepared_image.take().ok_or(STALE)?
        };
        // Only a verified local, inert blob; never give browser navigation a server URL or
        // untrusted filename (including active types/path syntax). Never report disk success.
        let document = window.document().ok_or(ClientError::Unsupported)?;
        let body = document.body().ok_or(ClientError::Unsupported)?;
        let anchor = document.create_element("a").map_err(|_| ClientError::Unsupported)?
            .dyn_into::<HtmlAnchorElement>().map_err(|_| ClientError::Unsupported)?;
        let array = Uint8Array::from(prepared.bytes.as_slice());
        let bag = BlobPropertyBag::new();
        bag.set_type("application/octet-stream");
        let payload = Blob::new_with_u8_array_sequence_and_options(&Array::of1(array.as_ref()), &bag)
            .map_err(|_| ClientError::Unsupported)?;
        array.fill(0, 0, array.length());
        let url = Url::create_object_url_with_blob(&payload).map_err(|_| ClientError::Unsupported)?;
        let revoke_url = url.clone();
        let clean = Closure::once_into_js(move || { let _ = Url::revoke_object_url(&revoke_url); });
        if window.set_timeout_with_callback_and_timeout_and_arguments_0(clean.unchecked_ref(), 30_000).is_err() {
            let _ = Url::revoke_object_url(&url);
            return Err(ClientError::Unsupported);
        }
        anchor.set_href(&url);
        anchor.set_download(target.safe_filename());
        anchor.set_hidden(true);
        body.append_child(&anchor).map_err(|_| ClientError::Unsupported)?;
        anchor.click();
        anchor.remove();
        Ok(())
    }
}

fn header(res: &Response, name: &str) -> Result<String, ClientError> {
    res.headers().get(name).map(|v| v.unwrap_or_default()).map_err(|_| BAD)
}

async fn exchange(window: &Window, url: &str, method: &str, post: Option<(&str, &str)>, signal: &web_sys::AbortSignal)
    -> Result<Response, ClientError>
{
    let options = RequestInit::new();
    options.set_method(method);
    options.set_mode(RequestMode::SameOrigin);
    options.set_redirect(RequestRedirect::Error);
    options.set_cache(RequestCache::NoStore);
    options.set_referrer_policy(ReferrerPolicy::StrictOrigin);
    options.set_signal(Some(signal));
    options.set_credentials(if post.is_some() { RequestCredentials::SameOrigin } else { RequestCredentials::Omit });
    if let Some((_, body)) = post { options.set_body(&body.into()); }
    let req = Request::new_with_str_and_init(url, &options).map_err(|_| BAD)?;
    if let Some((proof, _)) = post {
        req.headers().set("content-type", "application/json").map_err(|_| BAD)?;
        req.headers().set("x-vade-csrf", proof).map_err(|_| BAD)?;
    }
    let response = JsFuture::from(window.fetch_with_request(&req)).await
        .map_err(|_| if signal.aborted() { ClientError::Timeout } else { ClientError::CoreUnavailable })?
        .dyn_into::<Response>().map_err(|_| BAD)?;
    if response.redirected() || response.url() != url { return Err(BAD); }
    Ok(response)
}

fn known_image_container(mime: &str, bytes: &[u8]) -> bool {
    match mime {
        "image/png" => bytes.starts_with(b"\x89PNG\r\n\x1a\n"),
        "image/jpeg" => bytes.starts_with(b"\xff\xd8\xff"),
        "image/webp" => bytes.starts_with(b"RIFF") && bytes.get(8..12) == Some(b"WEBP"),
        _ => false,
    }
}

fn hex(raw: &[u8]) -> String {
    use std::fmt::Write;
    let mut s = String::with_capacity(raw.len() * 2);
    for byte in raw { let _ = write!(&mut s, "{byte:02x}"); }
    s
}
