"""Isolate public caps probes and new client initialization from live GL contexts.

Both upstream paths change actual GL state outside vrend's current-context cache.
Caps probes delete their bound temporary framebuffer; new client creation binds
the new empty framebuffer. Returning through HOST synchronizes both context
caches, so the next guest submission switches back to its own preserved state.
"""
import hashlib
from pathlib import Path

SOURCE_SHA256 = '18facfff910692229c39b484d89a80fd57e03c20f14fe82c6fd79a297f12e654'
REPLACEMENTS = (
    ('      if (state.vrend_initialized)\n'
     '         vrend_renderer_fill_caps(set, version, (union virgl_caps *)caps);',
     '      if (state.vrend_initialized) {\n'
     '         vrend_renderer_force_ctx_0();\n'
     '         vrend_renderer_fill_caps(set, version, (union virgl_caps *)caps);\n'
     '      }'),
    ('      ctx = vrend_renderer_context_create(ctx_id, nlen, name);\n'
     '      break;',
     '      ctx = vrend_renderer_context_create(ctx_id, nlen, name);\n'
     '      vrend_renderer_force_ctx_0();\n'
     '      break;'),
)


def apply(source):
    api = Path(source) / 'src/virglrenderer.c'
    original = api.read_bytes()
    if hashlib.sha256(original).hexdigest() != SOURCE_SHA256:
        raise RuntimeError('Pinned context API source changed or overlay already applied')
    text = original.decode('utf-8')
    if any(text.count(before) != 1 for before, _ in REPLACEMENTS):
        raise RuntimeError('Pinned public context isolation anchor changed/duplicated')
    for before, after in REPLACEMENTS:
        text = text.replace(before, after)
    api.write_text(text)
    return (api,)
