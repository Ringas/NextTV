//! Minimal HTTP-TS placeholder.
//! Real implementation would use Android's network stack via JNI
//! or a lightweight HTTP client that respects system proxy/certificates.

use super::ProtocolHandler;
use crate::error::{EngineError, Result};

pub struct HttpTsHandler {
    url: Option<String>,
    // In production: connection handle, buffer, etc.
}

impl HttpTsHandler {
    pub fn new() -> Self {
        Self { url: None }
    }
}

impl ProtocolHandler for HttpTsHandler {
    fn open(&mut self, url: &str) -> Result<()> {
        // TODO: real HTTP GET with Range / keep-alive
        // For now just record the URL
        self.url = Some(url.to_string());
        log::debug!("HttpTsHandler open: {}", url);
        Ok(())
    }

    fn read(&mut self, _buf: &mut [u8]) -> Result<usize> {
        // Placeholder – real code would read from socket / HTTP body
        Err(EngineError::Network("not implemented".into()))
    }

    fn close(&mut self) {
        self.url = None;
    }
}