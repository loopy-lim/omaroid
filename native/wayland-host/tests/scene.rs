#[allow(dead_code, unused_imports)]
mod common;
#[allow(dead_code)]
#[path = "common/desktop.rs"]
mod desktop;
use common::*;
use desktop::Desktop;
use loopy_wayland::display_target::DisplayTarget;
use loopy_wayland::scene::{compose, Layer};

fn layer(bytes: &[u8], width: i32, height: i32, stride: i32, format: u32, x: i32, y: i32) -> Layer {
    Layer {
        layout: Layout::checked(0, width, height, stride, format, bytes.len()).unwrap(),
        bytes: Arc::from(bytes),
        x,
        y,
    }
}

#[test]
fn scene_clips_padded_sources_and_blends_premultiplied_alpha_in_order() {
    let layers = [
        layer(
            &[
                20, 40, 80, 0, 20, 40, 80, 0, 9, 9, 9, 9, 20, 40, 80, 0, 20, 40, 80, 0,
            ],
            2,
            2,
            12,
            1,
            0,
            0,
        ),
        layer(&[90, 0, 0, 255, 0, 50, 0, 128], 2, 1, 8, 0, -1, 0),
        layer(&[0, 0, 30, 255], 1, 1, 4, 0, 1, 1),
    ];
    assert_eq!(
        compose(2, 2, &layers).unwrap(),
        [10, 70, 40, 255, 20, 40, 80, 255, 20, 40, 80, 255, 0, 0, 30, 255]
    );
}

#[test]
fn scene_rejects_truncated_snapshots_before_drawing() {
    let mut bad = layer(&[1, 2, 3, 255], 1, 1, 4, 0, 0, 0);
    bad.bytes = Arc::from([1, 2, 3]);
    assert!(compose(1, 1, &[bad]).is_err());
    assert!(compose(0, 1, &[]).is_err());
}

struct SceneTarget(Arc<Mutex<Vec<Layer>>>);
impl Target for SceneTarget {
    fn dimensions(&self) -> (i32, i32) {
        (2, 1)
    }
    fn render(&mut self, _: &Layout, _: &[u8]) -> std::io::Result<()> {
        Err(std::io::Error::other(
            "GPU targets must receive original scene layers",
        ))
    }
    fn render_scene(&mut self, _: i32, _: i32, layers: &[Layer]) -> std::io::Result<()> {
        *self.0.lock().unwrap() = layers.to_vec();
        Ok(())
    }
    fn renderer_info(&self) -> String {
        "renderer=test-scene".into()
    }
}

#[test]
fn wayland_scene_retains_original_bgra_snapshots_and_subsurface_order() {
    let layers = Arc::new(Mutex::new(vec![]));
    let (target, control) = DisplayTarget::attached(Box::new(SceneTarget(layers.clone()))).unwrap();
    let mut desktop = Desktop::with_target("gpu-scene", Box::new(target));
    desktop.map();
    assert_eq!(control.renderer_info(), "renderer=test-scene");
    bind(
        &mut desktop.stream,
        &desktop.globals,
        "wl_subcompositor",
        13,
        1,
    );
    desktop.send(4, 0, &[14]);
    desktop.send(13, 1, &[15, 14, 8]);
    desktop.send(15, 1, &[1, 0]);
    desktop.send(14, 1, &[12, 0, 0]);
    desktop.send(14, 6, &[]);
    desktop.send(8, 6, &[]);
    thread::sleep(Duration::from_millis(20));
    desktop.events();
    {
        let scene = layers.lock().unwrap();
        assert_eq!(scene.len(), 2);
        assert_eq!(&*scene[0].bytes, &[10, 20, 30, 255, 40, 50, 60, 255]);
        assert_eq!(
            (scene[0].x, scene[0].y, scene[1].x, scene[1].y),
            (0, 0, 1, 0)
        );
    }
    desktop.send(15, 3, &[8]); // place child below parent
    desktop.send(8, 6, &[]);
    thread::sleep(Duration::from_millis(20));
    desktop.events();
    let scene = layers.lock().unwrap();
    assert_eq!((scene[0].x, scene[1].x), (1, 0));
}
