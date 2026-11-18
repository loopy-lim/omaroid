// Stage 0 probe shim: libhwui.so hard-references framework-provided
// symbols (e.g. createHeifDecoder(), normally registered by the Java
// framework inside zygote-forked app processes). A plain Termux native
// executable has no Java framework, so the dynamic linker refuses to load
// libhwui even though the probe never decodes HEIF. These stubs satisfy
// link-time resolution only; the video chain does not touch HEIF, so a
// call would already be a probe failure independent of the stub.

// Exact Itanium mangling libhwui expects: _Z17createHeifDecoderv
// (createHeifDecoder() returning a decoder handle).
extern "C" void* _Z17createHeifDecoderv() { return 0; }
