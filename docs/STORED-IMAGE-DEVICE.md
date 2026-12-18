# Desktop: save the stored image from a message

A text-only model may let you select **仍然发送**. The message then treats the
compressed image as a file and marks that the model did not read it. After the
message is accepted, **下载存储图片** verifies the bytes already stored by Core;
**保存压缩图** opens the native file picker. The selected original is not
retained, downloaded, uploaded again, or opened automatically.

On Desktop this requires the originating device's verified Noise pairing and
a system-trusted HTTPS connection to the same Core. The download uses the
existing owner-checked data-plane endpoint. A different device may see the
message's attachment metadata but cannot use this operation to read its
bytes. Switching the session or connection invalidates the current save.
The destination must be a new file and the destination filesystem must support
hard links for the safe no-overwrite commit; otherwise nothing is published.
Neither a preview in memory nor a staged/unsent upload is downloadable.

This change does not enable browser download, cross-device sharing, fetching
arbitrary file types from Desktop, or retention of original images. Android's
existing authenticated system-document save is a separate implementation.

Desktop also requests the server's WebP thumbnail for displayed, sent
image parts. The request uses the same verified device and HTTPS connection;
it never runs for a staged file or uses the original selection as that
thumbnail. A verified server thumbnail replaces the normalized local preview.
If Core denies the request or has no thumbnail codec, an existing legitimate
local normalized preview remains usable; otherwise the image card shows a
type icon. Core's source hash in the thumbnail ETag is not a claim about the
compressed derivative's digest. The rendered dimensions must match the bounded
static WebP header. Downloading still requires a separate explicit action and
returns only the full **stored compressed copy**, not the preview.

The 「模型未读取」 badge is known for the current send only when the user
actually chose the file fallback for a selected image. The existing FilePart
history does not encode that decision. An ordinary image file is not relabeled
from its MIME type after restart; its owner can still retrieve the stored copy.

The native save checks that the selected parent has no symbolic links, then
rechecks its identity immediately before the no-replacement link. The final UI
ownership check and link run in the same event callback. This is not a
filesystem-directory-handle guarantee against simultaneous external path
replacement or a guarantee that a remote socket cannot change immediately
after its final check.

History previews are bound to the actual clicked post even when several
posts refer to the same deduplicated blob. If that post or the trusted session
disappears, another row cannot act as its substitute. If the server thumbnail
fails, a still-loaded normalized local preview is expressly marked as local;
without such a preview the card and overlay show the attachment type icon.
The history preview starts after submission. Separately, the composer
shows a 56dp local preview/placeholder immediately, then swaps in a verified
server thumbnail for a fresh, successfully uploaded image from this process.
Only the exact live pick, upload receipt and current owner can request it.
A real server refusal (including 404 or the no-codec 415) shows a type icon,
without changing the genuine uploaded status. Removing, submitting, switching
connection, or reopening an unsent draft retires this preview route. Restored
needs-reselection chips do not fetch bytes, regain consent, or upload
themselves.
