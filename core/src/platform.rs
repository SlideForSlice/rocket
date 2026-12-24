use std::path::Path;

use crate::protocol::{Failure, Fields, Orientation, Request, Theme};

pub trait Platform {
    fn prepare(&mut self, agent: &Path, serial: Option<&str>) -> Result<Fields, Failure>;
    fn install(&mut self, app: &Path) -> Result<Fields, Failure>;
    fn start(&mut self, app: &str) -> Result<(), Failure>;
    fn clear_data(&mut self, app: &str) -> Result<(), Failure>;
    fn open(&mut self, app: &str) -> Result<(), Failure>;
    fn open_link(&mut self, app: &str, link: &str) -> Result<(), Failure>;
    fn rotate(&mut self, orientation: Orientation) -> Result<(), Failure>;
    fn permission(&mut self, app: &str, permission: &str, allow: bool) -> Result<(), Failure>;
    fn set_location(&mut self, latitude: f64, longitude: f64) -> Result<(), Failure>;
    fn add_photo(&mut self, photo: &Path) -> Result<(), Failure>;
    fn set_offline(&mut self, offline: bool) -> Result<(), Failure>;
    fn set_theme(&mut self, theme: Theme) -> Result<(), Failure>;
    fn set_language(&mut self, app: &str, language: &str) -> Result<(), Failure>;
    fn start_video(&mut self) -> Result<(), Failure>;
    fn stop_video(&mut self, video: &Path) -> Result<(), Failure>;
    fn allow_notifications(&mut self) -> Result<(), Failure>;
    fn stop(&mut self, app: &str) -> Result<(), Failure>;
    fn save_state(&mut self, app: &str, name: &str) -> Result<(), Failure>;
    fn load_state(&mut self, app: &str, name: &str) -> Result<(), Failure>;
    fn logs(&mut self, tag: &str) -> Result<Fields, Failure>;
    fn ask_agent(&mut self, request: &Request, timeout_ms: u32) -> Result<Fields, Failure>;
    fn screenshot(&mut self, id: u32) -> Option<Vec<u8>>;
}
