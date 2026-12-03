#!/usr/bin/env node
/**
 * IDUCar A5 offline car-model optimiser.
 *
 * Our own code. It reads the owner's Sketchfab GLB at build time on a PC and
 * writes a smaller GLB OUTSIDE the repository. The model is CC BY-NC-SA 4.0
 * and must never be committed, bundled in assets/res, or shipped in a build.
 *
 * Usage:
 *   node optimize-car-model.mjs <in.glb> <out.glb> [--report report.json]
 */
import fs from 'node:fs';
import path from 'node:path';
import { NodeIO } from '@gltf-transform/core';
import { KHRONOS_EXTENSIONS } from '@gltf-transform/extensions';
import { prune, simplifyPrimitive, textureCompress, weld } from '@gltf-transform/functions';
import { MeshoptSimplifier } from 'meshoptimizer';
import sharp from 'sharp';

const args = process.argv.slice(2);
const input = args[0];
const output = args[1];
const reportArg = args.indexOf('--report');
const reportPath = reportArg >= 0 ? args[reportArg + 1] : null;
if (!input || !output) {
  console.error('Usage: node optimize-car-model.mjs <in.glb> <out.glb> [--report report.json]');
  process.exit(1);
}

const TARGET_TRIS = 120_000;
const TARGET_BYTES = 8 * 1024 * 1024;
const BODY_RATIO_MAX = 0.08;
const WHEEL_RATIO = 0.3;

const log = (...values) => console.log('[iducar-model]', ...values);

function nodeLabel(node) {
  const mesh = node.getMesh();
  const bits = [`name=${JSON.stringify(node.getName())}`];
  if (mesh) bits.push(`mesh=${JSON.stringify(mesh.getName())}`);
  bits.push(`children=${node.listChildren().length}`);
  const t = node.getTranslation();
  if (t.some((v) => v !== 0)) bits.push(`t=[${t.map((v) => v.toFixed(3)).join(',')}]`);
  const r = node.getRotation();
  if (r.some((v, i) => v !== (i === 3 ? 1 : 0))) {
    bits.push(`r=[${r.map((v) => v.toFixed(3)).join(',')}]`);
  }
  const s = node.getScale();
  if (s.some((v) => v !== 1)) bits.push(`s=[${s.map((v) => v.toFixed(3)).join(',')}]`);
  return bits.join(' ');
}

function printTree(node, depth = 0) {
  log('  '.repeat(depth) + nodeLabel(node));
  node.listChildren().forEach((child) => printTree(child, depth + 1));
}

function subtree(node) {
  return [node, ...node.listChildren().flatMap(subtree)];
}

function disposeSubtree(node) {
  // Children first; Property.dispose() detaches from parents.
  subtree(node).reverse().forEach((item) => item.dispose());
}

function countTriangles(document) {
  let tris = 0;
  for (const mesh of document.getRoot().listMeshes()) {
    for (const prim of mesh.listPrimitives()) {
      const indices = prim.getIndices();
      const position = prim.getAttribute('POSITION');
      if (!position) continue;
      tris += indices ? indices.getCount() / 3 : position.getCount() / 3;
    }
  }
  return Math.round(tris);
}

function rotateVector([x, y, z, w], [vx, vy, vz]) {
  const tx = 2 * (y * vz - z * vy);
  const ty = 2 * (z * vx - x * vz);
  const tz = 2 * (x * vy - y * vx);
  return [
    vx + w * tx + (y * tz - z * ty),
    vy + w * ty + (z * tx - x * tz),
    vz + w * tz + (x * ty - y * tx),
  ];
}

function isInteriorName(name) {
  return /YNC_ZXIP_IN_|YNC_IN_|_In_|_IN_/.test(name) ||
    /(^|_)In_(Plastic|Plas|Carpet|Silver|Metal|Glass|rubber|chrome)/i.test(name);
}

function removeInteriors(document) {
  const root = document.getRoot();
  const nodes = root.listNodes();
  const doomed = nodes.filter((node) => {
    if (!isInteriorName(node.getName())) return false;
    for (let p = node.getParentNode(); p; p = p.getParentNode()) {
      if (isInteriorName(p.getName())) return false;
    }
    return true;
  });
  let removed = 0;
  for (const node of doomed) {
    removed += subtree(node).length;
    disposeSubtree(node);
  }
  log(`interior nodes removed: ${doomed.length} roots, ${removed} nodes total`);
  return removed;
}

function findNode(root, regex) {
  return root.listNodes().find((node) => regex.test(node.getName())) || null;
}

function renameNode(root, regex, name) {
  const node = findNode(root, regex);
  if (node) {
    node.setName(name);
    log(`light/wheel rename: ${name}`);
  } else {
    log(`WARNING: node not found for ${regex}`);
  }
  return node;
}

/** Prefixes the whole lamp subtree so the renderer can target its materials. */
function renameLightSubtree(group, name) {
  if (!group) return;
  group.setName(name);
  const visit = (node) => {
    for (const child of node.listChildren()) {
      child.setName(`${name}_${child.getName()}`);
      visit(child);
    }
  };
  visit(group);
  log(`light subtree renamed: ${name} (${subtree(group).length} nodes)`);
}

function combinedLocalBounds(nodes) {
  const min = [Infinity, Infinity, Infinity];
  const max = [-Infinity, -Infinity, -Infinity];
  for (const node of nodes) {
    const mesh = node.getMesh();
    if (!mesh) continue;
    for (const prim of mesh.listPrimitives()) {
      const position = prim.getAttribute('POSITION');
      if (!position) continue;
      const array = position.getArray();
      for (let i = 0; i < array.length; i += 3) {
        for (let k = 0; k < 3; k++) {
          min[k] = Math.min(min[k], array[i + k]);
          max[k] = Math.max(max[k], array[i + k]);
        }
      }
    }
  }
  return { min, max };
}

/** Moves the spin geometry into a child node so the brake can stay still. */
function normalizeFrontWheel(document, wheelNode, name) {
  if (!wheelNode) return null;
  const spin = document.createNode(`spin_${name.split('_')[1]}`);
  const children = [...wheelNode.listChildren()];
  for (const child of children) {
    const isBrake = /Breaks|Break|Caliper|Disc/i.test(child.getName());
    wheelNode.removeChild(child);
    if (isBrake) {
      child.setName(`brake_${name.split('_')[1]}`);
      wheelNode.addChild(child);
    } else {
      spin.addChild(child);
    }
  }
  wheelNode.addChild(spin);
  wheelNode.setName(name);
  return { wheel: wheelNode, spin };
}

/**
 * Splits one rear primitive by the car's lateral sign. The vertices are shifted
 * by the side's axle centre so the new wheel node can sit on that pivot.
 */
function splitRearPrimitive(document, prim, side, center, targetNode, label) {
  const position = prim.getAttribute('POSITION');
  if (!position) return 0;
  const positions = position.getArray();
  const indices = prim.getIndices()?.getArray();
  const triCount = indices ? indices.length / 3 : position.getCount() / 3;
  const wanted = [];
  for (let t = 0; t < triCount; t++) {
    const i0 = indices ? indices[t * 3] : t * 3;
    const i1 = indices ? indices[t * 3 + 1] : t * 3 + 1;
    const i2 = indices ? indices[t * 3 + 2] : t * 3 + 2;
    const cx = (positions[i0 * 3] + positions[i1 * 3] + positions[i2 * 3]) / 3;
    const keep = side === 'left' ? cx > 0 : cx <= 0;
    if (keep) wanted.push(i0, i1, i2);
  }
  if (wanted.length === 0) return 0;

  const remap = new Map();
  for (const old of wanted) {
    if (!remap.has(old)) remap.set(old, remap.size);
  }
  const newIndices = new Uint32Array(wanted.length);
  for (let i = 0; i < wanted.length; i++) newIndices[i] = remap.get(wanted[i]);

  const mesh = document.createMesh(label);
  const newPrim = document.createPrimitive().setMaterial(prim.getMaterial());
  for (const semantic of prim.listSemantics()) {
    const attr = prim.getAttribute(semantic);
    const source = attr.getArray();
    const elementSize = source.length / attr.getCount();
    const Out = source.constructor;
    const out = new Out(remap.size * elementSize);
    let write = 0;
    for (const [oldIndex] of remap) {
      for (let k = 0; k < elementSize; k++) {
        let value = source[oldIndex * elementSize + k];
        if (semantic === 'POSITION') value -= center[k];
        out[write++] = value;
      }
    }
    const accessor = document
      .createAccessor(`${label}_${semantic}`)
      .setType(attr.getType())
      .setArray(out)
      .setNormalized(attr.getNormalized());
    newPrim.setAttribute(semantic, accessor);
  }
  newPrim.setIndices(
    document.createAccessor(`${label}_indices`).setType('SCALAR').setArray(newIndices),
  );
  mesh.addPrimitive(newPrim);
  const child = document.createNode(label).setMesh(mesh);
  targetNode.addChild(child);
  return newIndices.length / 3;
}

function normalizeRearWheels(document) {
  const root = document.getRoot();
  const rearGroups = root
    .listNodes()
    .filter((node) => /^REAR_(TYRE|WHEELS)$/i.test(node.getName()));
  if (rearGroups.length === 0) return null;

  const parts = rearGroups.flatMap((group) => group.listChildren());
  if (parts.length === 0) return null;

  // Side centres in the rear groups' local space. Left is +X (FL node is +X).
  const leftMin = [Infinity, Infinity, Infinity];
  const leftMax = [-Infinity, -Infinity, -Infinity];
  const rightMin = [Infinity, Infinity, Infinity];
  const rightMax = [-Infinity, -Infinity, -Infinity];
  for (const part of parts) {
    const mesh = part.getMesh();
    if (!mesh) continue;
    for (const prim of mesh.listPrimitives()) {
      const position = prim.getAttribute('POSITION');
      if (!position) continue;
      const array = position.getArray();
      for (let i = 0; i < array.length; i += 3) {
        const targetMin = array[i] > 0 ? leftMin : rightMin;
        const targetMax = array[i] > 0 ? leftMax : rightMax;
        for (let k = 0; k < 3; k++) {
          targetMin[k] = Math.min(targetMin[k], array[i + k]);
          targetMax[k] = Math.max(targetMax[k], array[i + k]);
        }
      }
    }
  }
  const leftCenter = leftMin.map((v, k) => (v + leftMax[k]) / 2);
  const rightCenter = rightMin.map((v, k) => (v + rightMax[k]) / 2);

  const parent = rearGroups[0].getParentNode();
  if (!parent) throw new Error('rear wheel groups have no parent');
  const rotation = rearGroups[0].getRotation();

  const makeWheel = (name, centre, side, spinName) => {
    const wheel = document.createNode(name).setRotation(rotation);
    wheel.setTranslation(rotateVector(rotation, centre));
    parent.addChild(wheel);
    const spin = document.createNode(spinName);
    wheel.addChild(spin);
    return { wheel, spin, side, centre };
  };
  const left = makeWheel('wheel_rl', leftCenter, 'left', 'spin_rl');
  const right = makeWheel('wheel_rr', rightCenter, 'right', 'spin_rr');

  let triangles = 0;
  for (const part of parts) {
    const mesh = part.getMesh();
    if (!mesh) continue;
    const isBrake = /Breaks|Break|Caliper|Disc|Metal/i.test(part.getName());
    for (const side of [left, right]) {
      const spinTarget = side.spin;
      const brakeTarget = side.wheel;
      for (const prim of mesh.listPrimitives()) {
        const label = `${part.getName().replace(/[^a-zA-Z0-9]+/g, '_')}_${side.side}`;
        triangles += splitRearPrimitive(
          document,
          prim,
          side.side,
          side.centre,
          isBrake ? brakeTarget : spinTarget,
          label,
        );
      }
    }
    disposeSubtree(part);
  }
  rearGroups.forEach((group) => group.dispose());

  log(
    `rear wheels split: rl centre=[${leftCenter.map((v) => v.toFixed(3)).join(',')}] ` +
      `rr centre=[${rightCenter.map((v) => v.toFixed(3)).join(',')}] tris=${triangles}`,
  );
  return { left, right };
}

async function main() {
  if (!fs.existsSync(input)) throw new Error(`input not found: ${input}`);
  const io = new NodeIO().registerExtensions(KHRONOS_EXTENSIONS);
  const document = await io.read(input);
  const root = document.getRoot();
  const scene = root.listScenes()[0];

  log('--- node tree ---');
  scene.listChildren().forEach((node) => printTree(node));

  removeInteriors(document);

  // Front wheels are already separate nodes at the axle centre.
  const fl = normalizeFrontWheel(
    document,
    findNode(root, /EX_FL_RIMS_MESH$/i),
    'wheel_fl',
  );
  const fr = normalizeFrontWheel(
    document,
    findNode(root, /EX_FR_RIMS_MESH$/i),
    'wheel_fr',
  );
  if (fl) log(`front-left wheel pivot t=[${fl.wheel.getTranslation().map((v) => v.toFixed(3)).join(',')}]`);
  if (fr) log(`front-right wheel pivot t=[${fr.wheel.getTranslation().map((v) => v.toFixed(3)).join(',')}]`);

  let rear = null;
  try {
    rear = normalizeRearWheels(document);
  } catch (error) {
    log(`WARNING: rear wheel split failed: ${error.message}`);
  }

  renameLightSubtree(findNode(root, /EX_HEAD_LAMPS_MESH$/i), 'light_head');
  renameLightSubtree(findNode(root, /EX_FOG_LAMPS_MESH$/i), 'light_fog');
  renameLightSubtree(findNode(root, /REAR_BREAKLIGHT_GLOW_MESH$/i), 'light_brake');

  // Weld without joining/flattening across wheel or light nodes.
  await document.transform(weld({ tolerance: 0.0001 }));

  await MeshoptSimplifier.ready;

  // Map mesh -> wheel/brake group so the two ratios stay separated.
  const wheelMeshes = new Set();
  for (const node of root.listNodes()) {
    let isWheel = false;
    for (let p = node; p; p = p.getParentNode()) {
      if (/^wheel_(fl|fr|rl|rr)$/.test(p.getName())) {
        isWheel = true;
        break;
      }
    }
    if (isWheel && node.getMesh()) wheelMeshes.add(node.getMesh());
  }

  const bodyPrims = [];
  const wheelPrims = [];
  for (const mesh of root.listMeshes()) {
    for (const prim of mesh.listPrimitives()) {
      (wheelMeshes.has(mesh) ? wheelPrims : bodyPrims).push(prim);
    }
  }
  const countPrimTris = (prims) => {
    let tris = 0;
    for (const prim of prims) {
      const indices = prim.getIndices();
      const position = prim.getAttribute('POSITION');
      tris += indices ? indices.getCount() / 3 : (position?.getCount() || 0) / 3;
    }
    return Math.round(tris);
  };
  const beforeBody = countPrimTris(bodyPrims);
  const beforeWheels = countPrimTris(wheelPrims);
  log(`triangles before simplify: body=${beforeBody} wheels=${beforeWheels} total=${beforeBody + beforeWheels}`);

  const wheelAfter = Math.round(beforeWheels * WHEEL_RATIO);
  const bodyBudget = Math.max(10_000, TARGET_TRIS - wheelAfter);
  let bodyRatio = Math.min(BODY_RATIO_MAX, Math.max(0.01, bodyBudget / Math.max(1, beforeBody)));
  log(`simplify ratios: body=${bodyRatio.toFixed(4)} wheels=${WHEEL_RATIO}`);

  for (const prim of wheelPrims) {
    simplifyPrimitive(prim, {
      simplifier: MeshoptSimplifier,
      ratio: WHEEL_RATIO,
      error: 0.01,
    });
  }
  const simplifyBody = (ratio) => {
    for (const prim of bodyPrims) {
      simplifyPrimitive(prim, {
        simplifier: MeshoptSimplifier,
        ratio,
        error: 0.02,
      });
    }
  };
  simplifyBody(bodyRatio);

  let afterTotal = countTriangles(document);
  let pass = 0;
  while (afterTotal > TARGET_TRIS && pass < 3) {
    pass += 1;
    bodyRatio *= 0.7;
    log(`second body pass (${pass}) ratio=${bodyRatio.toFixed(4)} total=${afterTotal}`);
    simplifyBody(0.7);
    afterTotal = countTriangles(document);
  }
  log(`triangles after simplify: ${afterTotal}`);

  await document.transform(
    textureCompress({ encoder: sharp, resize: [1024, 1024], quality: 92 }),
  );
  await document.transform(prune());

  fs.mkdirSync(path.dirname(output), { recursive: true });
  await io.write(output, document);
  let bytes = fs.statSync(output).size;
  if (bytes > TARGET_BYTES) {
    log(`output ${bytes} bytes > ${TARGET_BYTES}; resizing textures to 512`);
    await document.transform(
      textureCompress({ encoder: sharp, resize: [512, 512], quality: 90 }),
    );
    await io.write(output, document);
    bytes = fs.statSync(output).size;
  }

  const wheels = [];
  for (const node of root.listNodes()) {
    if (!/^wheel_/.test(node.getName())) continue;
    const world = node.getWorldMatrix();
    wheels.push({
      name: node.getName(),
      localTranslation: node.getTranslation().map((v) => Number(v.toFixed(5))),
      worldPivot: [world[12], world[13], world[14]].map((v) => Number(v.toFixed(5))),
      children: node.listChildren().map((child) => child.getName()),
    });
  }
  const lights = root
    .listNodes()
    .filter((node) => /^light_/.test(node.getName()))
    .map((node) => ({ name: node.getName(), children: node.listChildren().length }));

  const triangles = countTriangles(document);
  const report = {
    input,
    output,
    bytes,
    mb: Number((bytes / (1024 * 1024)).toFixed(2)),
    triangles,
    targetTriangles: TARGET_TRIS,
    targetBytes: TARGET_BYTES,
    bodyRatio: Number(bodyRatio.toFixed(4)),
    wheelRatio: WHEEL_RATIO,
    wheels,
    rearWheelsSplit: rear !== null,
    lights,
    textures: root.listTextures().length,
    meshes: root.listMeshes().length,
    nodes: root.listNodes().length,
  };
  if (reportPath) {
    fs.mkdirSync(path.dirname(reportPath), { recursive: true });
    fs.writeFileSync(reportPath, JSON.stringify(report, null, 2));
    log(`report: ${reportPath}`);
  }
  log(`DONE ${output} ${report.mb} MB, ${triangles} triangles`);
  console.log(JSON.stringify(report, null, 2));
}

main().catch((error) => {
  console.error('[iducar-model] FAILED', error);
  process.exit(1);
});
