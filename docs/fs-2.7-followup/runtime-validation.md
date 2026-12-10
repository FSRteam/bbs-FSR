# Box client/world validation

The user requested a real client launch and world entry on the existing authorized
box, rather than stopping at build checks. The initial launch used exact code
`c8d968d302d4ab3cced0257d35f0358ade67fbc4` via the bundled `runClient` task.
NeoForge 21.1.222, Iris 1.8.8 and Sodium 0.6.13 loaded on Mesa llvmpipe/OpenGL 4.5.
An isolated superflat creative world was created, Dev joined, an enchanted diamond
sword rendered, and the FSR dashboard opened. F3 showed an active integrated server
and 49 FPS in the captured frame. No shaderpack was selected.

## Runtime finding

Opening the dashboard exposed two pixel-font vertex shaders calling the removed
three-argument `fog_distance(mat4, vec3, int)` function. Minecraft 1.21.1's actual
`fog.glsl` only accepts `(vec3, int)`, and its vanilla text shader passes Position.
Both FSR text shaders now use `fog_distance(Position, FogShape)`. Their unused
IViewRotMat declarations and JSON uniform entries are removed together.
This fixes a concrete GPU shader compilation failure outside the seven source
commits, discovered by the requested runtime check. Tests and fixtures are unchanged.

The updated source will be committed/pushed, checked on the exact box SHA, and
launched again into the saved validation world before this smoke result is closed.
Full export timing, Gizmo manipulation, multiple views, physical audio devices and
shaderpack rendering are separate from client/world startup. The box lacks the
native flite narrator library and a usable physical OpenAL output device.
