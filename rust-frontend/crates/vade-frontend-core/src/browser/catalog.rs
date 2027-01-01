//! Only two fixed read methods on the already-authenticated data-plane socket.
use super::*;

// A route can unmount while waiting. Retire only our outstanding read slot;
// a late response is ignored by the monotonically increasing RPC id. Without
// this the response deadline would be dropped with the future and an unanswered
// catalog read could leave subsequent browser requests perpetually Busy.
struct PendingRead<'a> { shared: &'a Rc<Shared>, id: Option<u32> }
impl Drop for PendingRead<'_> {
    fn drop(&mut self) {
        let mut state = self.shared.state.borrow_mut();
        if state.pending.as_ref().is_some_and(|p| !p.write && Some(p.id) == self.id) {
            state.pending.take();
        }
    }
}
impl BrowserClient {
    fn read_guard(&self) -> PendingRead<'_> {
        PendingRead { shared: &self.shared, id: self.shared.state.borrow().number.checked_add(1) }
    }
    pub(super) async fn catalog_tasks(&self, cursor: Option<TaskCursor>, filter: TaskFilter) -> Result<TaskPage, ClientError> {
        let _busy = self.exclusive()?;
        let socket = self.online()?;
        let _pending = self.read_guard();
        let result = self.rpc(&socket, Method::TaskList, crate::secondary::decode::tasks_request(cursor.as_ref(), filter), false).await?;
        if !current_socket(&self.shared, &socket) || !self.valid_lease() { return Err(ClientError::PairingChanged); }
        let page = crate::secondary::decode::tasks(&result)?;
        if page.tasks.iter().any(|row| {
            filter.kind.is_some_and(|kind| row.kind != Some(kind))
                || filter.state.is_some_and(|state| row.state != state.wire())
        }) { return Err(ClientError::ProtocolMismatch); }
        Ok(page)
    }
    pub(super) async fn catalog_modules(&self) -> Result<Vec<ModuleEntry>, ClientError> {
        let _busy = self.exclusive()?;
        let socket = self.online()?;
        let _pending = self.read_guard();
        let result = self.rpc(&socket, Method::ModuleList, json!({}), false).await?;
        if !current_socket(&self.shared, &socket) || !self.valid_lease() { return Err(ClientError::PairingChanged); }
        crate::secondary::decode::modules(&result)
    }
}

impl BrowserClient {
    pub(super) async fn catalog_page(&self,page:ModulePageRef)->Result<PassivePage,ClientError> {
        let _busy=self.exclusive()?;
        let socket=self.online()?;
        // The picker is not an authority. Revalidate the exact tuple against
        // this connection's current catalog before each explicit page open.
        let read=|method,params| {
            let sock=socket.clone();
            async move {
                let _pending=self.read_guard();
                let out=self.rpc(&sock,method,params,false).await?;
                if !current_socket(&self.shared,&sock) || !self.valid_lease(){ return Err(ClientError::PairingChanged) }
                Ok(out)
            }
        };
        let catalog=crate::secondary::decode::modules(&read(Method::ModuleList,json!({})).await?)?;
        if !catalog.iter().flat_map(|m|&m.readable).any(|p| p==&page) {
            return Err(ClientError::PermissionDenied);
        }
        let params=json!({"module_id":page.module,"instance_id":page.instance,"page_id":page.page});
        let schema=read(Method::ModuleSchema,params.clone()).await?;
        let view=crate::secondary::passive::plan(&schema)?;
        let state=if view.needs_state(){Some(read(Method::ModuleState,params).await?)}else{None};
        view.render(state.as_ref())
    }
}
