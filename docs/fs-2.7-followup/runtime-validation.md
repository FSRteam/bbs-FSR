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

## Verified relaunch

Exact updated code `95611c5e87e830d5946abecd6b1d0ab5b718b4d8` passed
`check build apiCheck jar`, with all 29 existing custom checks actually executing.
The bundled `runClient` task then reopened the same saved world using Minecraft's
quick-play argument. The equipped enchanted sword survived the restart. The FSR
dashboard rendered, and neither `fog_distance` nor shader-compiler errors occurred.
The captured F3 frame showed 49 FPS and an active integrated server.

The game menu saved all dimensions and returned to the title screen. The title
screen's Quit Game action exited normally; `runClient` returned 0 and reported
BUILD SUCCESSFUL. [The runtime receipt](runtime/runtime-status.json) binds the
world, F3 and dashboard screenshots plus the log to the exact source commit.

The first client was ended through an X11 window-destruction command, causing a
BadDrawable error at shutdown. The final relaunch used the game's normal save/quit
flow; that shutdown error did not recur.

Full export timing, Gizmo manipulation, multiple views, physical audio devices and
shaderpack rendering are separate from client/world startup. The box lacks the
native flite narrator library and a usable physical OpenAL output device. The final
launch used the OpenAL null backend; this does not verify physical audio output.
