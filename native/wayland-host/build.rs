fn main() {
    println!("cargo:rerun-if-changed=src/android.c");
    println!("cargo:rerun-if-changed=src/gles.c");
    if std::env::var("CARGO_CFG_TARGET_OS").as_deref() == Ok("android") {
        cc::Build::new()
            .file("src/android.c")
            .file("src/gles.c")
            .warnings(true)
            .flag("-Werror")
            .compile("loopy_android");
        println!("cargo:rustc-link-lib=android");
        println!("cargo:rustc-link-lib=EGL");
        println!("cargo:rustc-link-lib=GLESv2");
    }
}
