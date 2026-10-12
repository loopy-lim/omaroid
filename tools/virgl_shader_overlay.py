"""Guard the pinned GLES broadcast output shader against dual-source limits.

FS_COLOR0_WRITES_ALL_CBUFS creates one output per draw buffer. Requiring
EXT_blend_func_extended on that shader causes Adreno 830 to apply the smaller
dual-source output limit even though these outputs use no secondary source.
Ordinary fragment shaders retain the extension for indexed output binding.
"""
import hashlib
from pathlib import Path


SOURCE_SHA256 = 'e08fe8ceebfebb3e6a050b74d0ea0ebbfab35b6be742b6f0c9b9149dd484c3e2'
BEFORE = ('         if (ctx->cfg->has_dual_src_blend)\n'
          '            emit_ext(glsl_strbufs, "EXT_blend_func_extended", "require");')
AFTER = BEFORE.replace('has_dual_src_blend)', 'has_dual_src_blend && !ctx->write_all_cbufs)')


def apply(source):
    """Validate the complete source and unique anchor before writing the overlay."""
    shader = Path(source) / 'src/vrend/vrend_shader.c'
    original = shader.read_bytes()
    if hashlib.sha256(original).hexdigest() != SOURCE_SHA256:
        raise RuntimeError('Pinned shader source changed or overlay already applied')
    text = original.decode('utf-8')
    if text.count(BEFORE) != 1:
        raise RuntimeError('Pinned shader broadcast extension anchor changed/duplicated')
    shader.write_text(text.replace(BEFORE, AFTER))
    return (shader,)
