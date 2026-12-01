use thiserror::Error;

#[derive(Error, Debug)]
pub enum EngineError {
    #[error("Invalid URL: {0}")]
    InvalidUrl(String),

    #[error("Unsupported protocol: {0}")]
    UnsupportedProtocol(String),

    #[error("Network error: {0}")]
    Network(String),

    #[error("Demux error: {0}")]
    Demux(String),

    #[error("Decoder error: {0}")]
    Decoder(String),

    #[error("No hardware decoder available for {0}")]
    NoHardwareDecoder(String),

    #[error("Surface not set")]
    SurfaceNotSet,

    #[error("Session already released")]
    SessionReleased,

    #[error("Internal error: {0}")]
    Internal(String),
}

pub type Result<T> = std::result::Result<T, EngineError>;