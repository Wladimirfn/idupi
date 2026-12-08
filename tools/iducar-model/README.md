# IDUCar car-model pipeline (A5)

Offline helper that turns the owner's Sketchfab **2024 Suzuki Celerio GL** GLB
(CC BY-NC-SA 4.0, personal use) into a small runtime model.

The model is **never** committed, bundled in `assets/`/`res/`, or shipped in a
build. This folder contains only our own script and its MIT/Apache-2.0 npm
dependencies. The input and every output live outside the repository.

## Usage

```bash
cd tools/iducar-model
npm ci
node optimize-car-model.mjs <in.glb> <out.glb> [--report report.json]
```

## What it does

1. Prints the full node tree (name, mesh, transforms) so the four wheels and
   the lights can be located.
2. Removes interior nodes (`YNC_ZXIP_IN_*`, `YNC_IN_*`, `..._In_*`).
3. Normalises the front wheel nodes to `wheel_fl`/`wheel_fr` with the pivot at
   the axle centre. The rim/tyre parts go under `spin_fl`/`spin_fr`; the brake
   caliper stays under the wheel, so it does not spin.
4. Splits the baked rear wheel meshes (`REAR_TYRE`, `REAR_WHEELS`) by the car's
   lateral sign into `wheel_rl`/`wheel_rr` with `spin_rl`/`spin_rr` and their
   axle pivots. If the split cannot be done, the script reports it and the app
   keeps only the front wheels spinning.
5. Renames the lamp assemblies to `light_head`, `light_fog` and `light_brake`
   without joining their materials.
6. Welds, then simplifies **per primitive**: body ~0.08 (lowered automatically
   to meet the target) and wheels 0.3. It never joins or flattens across wheel
   or light nodes.
7. Resizes textures to 1024 (512 if the GLB is still over 8 MB), prunes, and
   writes the report (triangles, size, wheel pivots, lights).

Target: **≤ 120k triangles and ≤ 8 MB**.

The pipeline needs Node 20+ and the `sharp` image backend, which is pulled in
by `@gltf-transform/functions`.
