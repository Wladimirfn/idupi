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

const TARGET_TRIS = 150_000;
const TARGET_BYTES = 12 * 1024 * 1024;
const MIN_PRIMITIVE_TRIS = 500;
const MIN_KEEP_FRACTION = 0.1; // quality gate: >1% of surface must keep >10%
const MIN_PRIMITIVE_AREA_SHARE = 0.01;

/**
 * Per-category simplification policy. `floor` is the minimum share of source
 * triangles a primitive keeps (tyres and wheel rims are allowed lower), and
 * `error` is meshoptimizer's target error as a fraction of the mesh radius:
 * simplification stops when the error bound is reached, so panels keep their
 * shape instead of collapsing into slivers.
 */
const CATEGORY = {
  body: { weight: 3.0, floor: 0.18, error: 0.004 },
  glass: { weight: 2.0, floor: 0.25, error: 0.01 },
  lights: { weight: 2.0, floor: 0.22, error: 0.008 },
  trim: { weight: 1.2, floor: 0.14, error: 0.03 },
  wheel: { weight: 1.0, floor: 0.115, error: 0.03, lockBorder: true },
  tyre: { weight: 0.5, floor: 0.12, error: 0.2, lockBorder: false },
  other: { weight: 1.0, floor: 0.12, error: 0.03 },
};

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
      tris += triangleCount(prim);
    }
  }
  return Math.round(tris);
}

function triangleCount(prim) {
  const indices = prim.getIndices();
  const position = prim.getAttribute('POSITION');
  return indices ? indices.getCount() / 3 : (position?.getCount() || 0) / 3;
}

/** Conservative triangle-area sum, in the primitive's local space. */
function surfaceArea(prim) {
  const position = prim.getAttribute('POSITION');
  const indices = prim.getIndices();
  if (!position) return 0;
  const array = position.getArray();
  if (!(array instanceof Float32Array)) return 0;
  const index = indices ? indices.getArray() : null;
  const count = index ? index.length : position.getCount();
  let area = 0;
  for (let i = 0; i + 2 < count; i += 3) {
    const a = (index ? index[i] : i) * 3;
    const b = (index ? index[i + 1] : i + 1) * 3;
    const c = (index ? index[i + 2] : i + 2) * 3;
    const ux = array[b] - array[a];
    const uy = array[b + 1] - array[a + 1];
    const uz = array[b + 2] - array[a + 2];
    const vx = array[c] - array[a];
    const vy = array[c + 1] - array[a + 1];
    const vz = array[c + 2] - array[a + 2];
    const cx = uy * vz - uz * vy;
    const cy = uz * vx - ux * vz;
    const cz = ux * vy - uy * vx;
    area += Math.sqrt(cx * cx + cy * cy + cz * cz) / 2;
  }
  return area;
}

/**
 * Softens the glass so the windshield does not mirror the sun/IBL into a
 * white wedge, and makes it more tinted so the light stage panel does not
 * show straight through the cabin.
 */
function tuneGlassMaterials(root) {
  const glass = /^(Windows|Glass_light|Glass_Reflector|Froasted_glass|Red_Glass)$/;
  for (const mat of root.listMaterials()) {
    const name = mat.getName() || '';
    if (!glass.test(name)) continue;
    if (/^(Windows|Glass_light|Red_Glass)$/.test(name)) {
      const base = mat.getBaseColorFactor();
      mat.setBaseColorFactor([base[0], base[1], base[2], 0.55]);
    }
    mat.setMetallicFactor(0);
    mat.setRoughnessFactor(0.4);
    log(`glass tuned: ${name} alpha=${mat.getBaseColorFactor()[3].toFixed(2)} rough=0.4`);
  }
}

function isInteriorMaterial(name) {
  return /^In_|^YNC_ZXIP_IN_|_In_Plas|_In_Plastic|_In_Silver/i.test(name || '');
}

/** Budget bucket for a primitive, based on its material and node ancestry. */
function categorize(node, material, wheel, light) {
  if (/Tire_Rubber/.test(material)) return 'tyre';
  if (wheel) return 'wheel';
  if (/EXT_CarPaint|EXT_Plastic/.test(material)) return 'body';
  if (/Windows|Glass_|Froasted_glass|Red_Glass|Bulb/.test(material)) return 'glass';
  if (light || /LIGHT|TAILLIGHT|BREAKLIGHT/.test(material)) return 'lights';
  if (/EXT_Chrome|EXT_Metal|EXT_Black_Plas_S|Fill|Mirror|Decals|Door_Pattern|Stripe_/.test(material)) {
    return 'trim';
  }
  return 'other';
}

/**
 * Removes interior leftovers that survived the node-name pass: the door cards
 * and trim are parented to exterior door meshes but use interior materials.
 */
function dropInteriorPrimitives(document) {
  const root = document.getRoot();
  const dropped = [];
  for (const mesh of root.listMeshes()) {
    for (const prim of [...mesh.listPrimitives()]) {
      const material = prim.getMaterial()?.getName() || '';
      if (!isInteriorMaterial(material)) continue;
      dropped.push({
        mesh: mesh.getName(),
        material,
        triangles: Math.round(triangleCount(prim)),
      });
      mesh.removePrimitive(prim);
      prim.dispose();
    }
  }
  for (const mesh of root.listMeshes()) {
    if (mesh.listPrimitives().length === 0) mesh.dispose();
  }
  log(
    `interior primitives dropped: ${dropped.length} ` +
      `(${Math.round(dropped.reduce((sum, item) => sum + item.triangles, 0))} tris)`,
  );
  return dropped;
}

/**
 * Drops tiny mechanical leftovers that sit fully inside the body volume and
 * are not exterior paint, glass, chrome, lights, badges or wheels.
 */
function dropTinyHidden(document) {
  const root = document.getRoot();
  const nodes = root.listNodes().filter((node) => node.getMesh());
  const items = [];
  const carMin = [Infinity, Infinity, Infinity];
  const carMax = [-Infinity, -Infinity, -Infinity];
  const isWheelNode = (node) => {
    for (let p = node; p; p = p.getParentNode()) {
      if (/^(wheel_(fl|fr|rl|rr)|REAR_TYRE|REAR_WHEELS|.*RIMS_MESH)$/i.test(p.getName())) {
        return true;
      }
    }
    return false;
  };
  const isVisibleMaterial = (name) =>
    /EXT_CarPaint|EXT_Plastic|Windows|Glass_|Froasted|Red_Glass|Bulb|EXT_Chrome|Mirror|Decals|Door_Pattern|Stripe_|Tire_Rubber|LIGHT|TAILLIGHT|BREAKLIGHT/i.test(
      name,
    );

  for (const node of nodes) {
    const mesh = node.getMesh();
    const matrix = node.getWorldMatrix();
    for (const prim of mesh.listPrimitives()) {
      const position = prim.getAttribute('POSITION');
      if (!position) continue;
      const mn = position.getMin([]);
      const mx = position.getMax([]);
      const a = [Infinity, Infinity, Infinity];
      const b = [-Infinity, -Infinity, -Infinity];
      for (let i = 0; i < 8; i++) {
        const p = [i & 1 ? mx[0] : mn[0], i & 2 ? mx[1] : mn[1], i & 4 ? mx[2] : mn[2]];
        const q = [
          matrix[0] * p[0] + matrix[4] * p[1] + matrix[8] * p[2] + matrix[12],
          matrix[1] * p[0] + matrix[5] * p[1] + matrix[9] * p[2] + matrix[13],
          matrix[2] * p[0] + matrix[6] * p[1] + matrix[10] * p[2] + matrix[14],
        ];
        for (let k = 0; k < 3; k++) {
          a[k] = Math.min(a[k], q[k]);
          b[k] = Math.max(b[k], q[k]);
        }
      }
      const tris = Math.round(triangleCount(prim));
      items.push({ node, mesh, prim, a, b, tris });
      for (let k = 0; k < 3; k++) {
        carMin[k] = Math.min(carMin[k], a[k]);
        carMax[k] = Math.max(carMax[k], b[k]);
      }
    }
  }
  const shrink = [0.08, 0.08, 0.08];
  const insideMin = carMin.map((v, k) => v + (carMax[k] - v) * shrink[k]);
  const insideMax = carMax.map((v, k) => v - (carMax[k] - v) * shrink[k]);
  const dropped = [];
  for (const item of items) {
    if (item.tris >= MIN_PRIMITIVE_TRIS) continue;
    if (isWheelNode(item.node)) continue;
    const material = item.prim.getMaterial()?.getName() || '';
    if (isVisibleMaterial(material)) continue;
    const inside = [0, 1, 2].every(
      (k) => item.a[k] >= insideMin[k] && item.b[k] <= insideMax[k],
    );
    if (!inside) continue;
    dropped.push({
      node: item.node.getName(),
      material,
      triangles: item.tris,
      reason: 'tiny part fully inside the body',
    });
    item.mesh.removePrimitive(item.prim);
    item.prim.dispose();
  }
  for (const mesh of root.listMeshes()) {
    if (mesh.listPrimitives().length === 0) mesh.dispose();
  }
  for (const entry of dropped) {
    log(
      `tiny hidden dropped: node=${entry.node} material=${entry.material} ` +
        `tris=${entry.triangles}`,
    );
  }
  log(`tiny hidden primitives dropped: ${dropped.length}`);
  return dropped;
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

/**
 * Drops primitives that are not car parts: baked decal/shadow sheets and
 * showroom planes. Rules are geometric so they work for any imported model:
 *  1. flat sheet: spans >= 85% of the car's longest axis in its longest
 *     dimension while its thinnest dimension is <= 5% of that length;
 *  2. flat plane entirely below the wheels (ground/shadow card);
 *  3. primitive extending beyond the carbody bbox by more than 25% on any side.
 * Every drop is logged by node, mesh, material and bounds, and recorded in
 * the report.
 */
function dropSheetPrimitives(document) {
  const root = document.getRoot();
  const items = [];
  const carMin = [Infinity, Infinity, Infinity];
  const carMax = [-Infinity, -Infinity, -Infinity];
  const bodyMin = [Infinity, Infinity, Infinity];
  const bodyMax = [-Infinity, -Infinity, -Infinity];
  const bodyNode = findNode(root, /CARBODY_MESH$/i);
  let hasBody = false;

  for (const node of root.listNodes()) {
    const mesh = node.getMesh();
    if (!mesh) continue;
    const m = node.getWorldMatrix();
    const isBody = bodyNode !== null && node === bodyNode;
    for (const prim of mesh.listPrimitives()) {
      const position = prim.getAttribute('POSITION');
      if (!position) continue;
      const mn = position.getMin([]);
      const mx = position.getMax([]);
      const a = [Infinity, Infinity, Infinity];
      const b = [-Infinity, -Infinity, -Infinity];
      for (let i = 0; i < 8; i++) {
        const p = [i & 1 ? mx[0] : mn[0], i & 2 ? mx[1] : mn[1], i & 4 ? mx[2] : mn[2]];
        const q = [
          m[0] * p[0] + m[4] * p[1] + m[8] * p[2] + m[12],
          m[1] * p[0] + m[5] * p[1] + m[9] * p[2] + m[13],
          m[2] * p[0] + m[6] * p[1] + m[10] * p[2] + m[14],
        ];
        for (let k = 0; k < 3; k++) {
          a[k] = Math.min(a[k], q[k]);
          b[k] = Math.max(b[k], q[k]);
        }
      }
      items.push({ node, mesh, prim, a, b });
      for (let k = 0; k < 3; k++) {
        carMin[k] = Math.min(carMin[k], a[k]);
        carMax[k] = Math.max(carMax[k], b[k]);
        if (isBody) {
          bodyMin[k] = Math.min(bodyMin[k], a[k]);
          bodyMax[k] = Math.max(bodyMax[k], b[k]);
          hasBody = true;
        }
      }
    }
  }

  const carDim = carMax.map((v, k) => v - carMin[k]);
  const carMaxDim = Math.max(...carDim);
  const wheelBottom = carMin[1] + carDim[1] * 0.02;
  const bodyDim = bodyMax.map((v, k) => v - bodyMin[k]);
  const bodyBox = hasBody ? { min: bodyMin, max: bodyMax, dim: bodyDim } : null;

  const dropped = [];
  for (const item of items) {
    const d = item.b.map((v, k) => v - item.a[k]);
    const maxD = Math.max(...d);
    const minD = Math.min(...d);
    const spansCar = maxD >= carMaxDim * 0.85;
    const flat = minD <= maxD * 0.05;
    const belowWheels = item.b[1] <= wheelBottom && flat;
    let reason = null;
    if (belowWheels) {
      reason = 'flat plane below the wheels';
    } else if (spansCar && flat) {
      reason = 'flat sheet spanning the car';
    } else if (bodyBox) {
      const margin = bodyBox.dim.map((v) => v * 0.25);
      const outside = [0, 1, 2].some(
        (k) => item.a[k] < bodyBox.min[k] - margin[k] || item.b[k] > bodyBox.max[k] + margin[k],
      );
      if (outside) reason = 'extends beyond the carbody bbox by >25%';
    }
    if (!reason) continue;
    dropped.push({
      node: item.node.getName(),
      mesh: item.mesh.getName(),
      material: item.prim.getMaterial()?.getName() || null,
      dims: d.map((v) => Number(v.toFixed(5))),
      min: item.a.map((v) => Number(v.toFixed(5))),
      max: item.b.map((v) => Number(v.toFixed(5))),
      reason,
    });
    item.mesh.removePrimitive(item.prim);
    item.prim.dispose();
  }
  for (const mesh of root.listMeshes()) {
    if (mesh.listPrimitives().length === 0) mesh.dispose();
  }
  for (const entry of dropped) {
    log(
      `sheet dropped: node=${entry.node} mesh=${entry.mesh} material=${entry.material} ` +
        `dims=[${entry.dims.join(',')}] reason=${entry.reason}`,
    );
  }
  log(`non-model primitives dropped: ${dropped.length}`);
  return dropped;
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
  const droppedInterior = dropInteriorPrimitives(document);
  const droppedTiny = dropTinyHidden(document);
  const droppedPrimitives = dropSheetPrimitives(document);
  tuneGlassMaterials(root);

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

  const isWheelNode = (node) => {
    for (let p = node; p; p = p.getParentNode()) {
      if (/^wheel_(fl|fr|rl|rr)$/.test(p.getName())) return true;
    }
    return false;
  };
  const isLightNode = (node) => {
    for (let p = node; p; p = p.getParentNode()) {
      if (/^light_/.test(p.getName())) return true;
    }
    return false;
  };

  const primInfo = [];
  for (const node of root.listNodes()) {
    const mesh = node.getMesh();
    if (!mesh) continue;
    for (const prim of mesh.listPrimitives()) {
      const material = prim.getMaterial()?.getName() || '';
      const category = categorize(node, material, isWheelNode(node), isLightNode(node));
      primInfo.push({
        prim,
        node: node.getName(),
        material,
        category,
        srcTris: Math.round(triangleCount(prim)),
        srcArea: surfaceArea(prim),
      });
    }
  }
  const sourceTriangles = primInfo.reduce((sum, item) => sum + item.srcTris, 0);
  const sourceArea = primInfo.reduce((sum, item) => sum + item.srcArea, 0);
  log(`visible source: ${sourceTriangles} tris in ${primInfo.length} primitives`);

  // Tyres first: the tread is thousands of disconnected islands, so meshopt
  // cannot reach the nominal 0.12 target. Measure their real floor and spend
  // the rest of the budget around it.
  const tyres = primInfo.filter((item) => item.category === 'tyre');
  const others = primInfo.filter((item) => item.category !== 'tyre');
  for (const item of tyres) {
    const target =
      item.srcTris <= MIN_PRIMITIVE_TRIS
        ? item.srcTris
        : Math.max(MIN_PRIMITIVE_TRIS, Math.ceil(item.srcTris * CATEGORY.tyre.floor));
    if (item.srcTris > MIN_PRIMITIVE_TRIS && target < item.srcTris) {
      simplifyPrimitive(item.prim, {
        simplifier: MeshoptSimplifier,
        ratio: target / item.srcTris,
        error: CATEGORY.tyre.error,
        lockBorder: false,
      });
    }
    item.target = target;
    item.outTris = Math.round(triangleCount(item.prim));
  }
  const tyreActual = tyres.reduce((sum, item) => sum + item.outTris, 0);
  const remainingBudget = Math.max(0, TARGET_TRIS - tyreActual);
  log(
    `tyres: source=${tyres.reduce((sum, item) => sum + item.srcTris, 0)} ` +
      `actual=${tyreActual} remainingBudget=${remainingBudget}`,
  );

  // Source-based floors (never below 500 triangles).
  for (const item of others) {
    const config = CATEGORY[item.category];
    item.floor =
      item.srcTris <= MIN_PRIMITIVE_TRIS
        ? item.srcTris
        : Math.max(MIN_PRIMITIVE_TRIS, Math.ceil(item.srcTris * config.floor));
    item.outTris = item.srcTris;
  }
  const floorOther = others.reduce((sum, item) => sum + item.floor, 0);
  const weightTotal = others.reduce(
    (sum, item) => sum + CATEGORY[item.category].weight * item.srcTris,
    0,
  );

  // Some categories (tyres, small trim) are topology-bound and cannot spend
  // their share. Feed the overrun back into the next pass so the ratio-bound
  // body absorbs it instead of blowing the 150k budget.
  let budget = remainingBudget;
  for (let pass = 1; pass <= 3; pass += 1) {
    let floorTotal = Math.min(floorOther, budget);
    let scale = 1;
    if (floorOther > budget && floorOther > 0) {
      scale = budget / floorOther;
      log(`budget tight: scaling floors by ${scale.toFixed(3)} (pass ${pass})`);
    }
    const extraBudget = Math.max(0, budget - floorTotal);
    const simplifiedThisPass = new Set();
    for (const item of others) {
      if (simplifiedThisPass.has(item.prim)) {
        item.outTris = Math.round(triangleCount(item.prim));
        continue;
      }
      const weight = CATEGORY[item.category].weight * item.srcTris;
      const floor = Math.floor(item.floor * scale);
      const extra = weightTotal > 0 ? (extraBudget * weight) / weightTotal : 0;
      const target = Math.min(item.srcTris, Math.max(floor, Math.round(floor + extra)));
      if (item.srcTris > MIN_PRIMITIVE_TRIS && target < item.outTris) {
        simplifyPrimitive(item.prim, {
          simplifier: MeshoptSimplifier,
          ratio: target / Math.max(1, item.outTris),
          error: CATEGORY[item.category].error,
          lockBorder: CATEGORY[item.category].lockBorder !== false,
        });
        item.outTris = Math.round(triangleCount(item.prim));
      }
      item.target = target;
      simplifiedThisPass.add(item.prim);
    }
    const total = primInfo.reduce((sum, item) => sum + item.outTris, 0);
    log(`budget pass ${pass}: budget=${Math.round(budget)} total=${total}`);
    if (total <= TARGET_TRIS || budget <= floorOther + 1) break;
    budget = Math.max(floorOther, budget - (total - TARGET_TRIS));
  }

  let afterTotal = primInfo.reduce((sum, item) => sum + item.outTris, 0);
  log(`triangles after simplify: ${afterTotal} (target ${TARGET_TRIS})`);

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
  const totalArea = primInfo.reduce((sum, item) => sum + item.srcArea, 0);
  const areaBased = totalArea > 1e-6;
  const failures = [];
  for (const item of primInfo) {
    const share = areaBased
      ? item.srcArea / totalArea
      : item.srcTris / Math.max(1, sourceTriangles);
    item.surfaceShare = Number(share.toFixed(5));
    if (
      share > MIN_PRIMITIVE_AREA_SHARE &&
      item.outTris < item.srcTris * MIN_KEEP_FRACTION
    ) {
      failures.push({
        node: item.node,
        material: item.material,
        sourceTris: item.srcTris,
        outputTris: item.outTris,
        keptPct: Number(((item.outTris / Math.max(1, item.srcTris)) * 100).toFixed(2)),
        surfaceShare: item.surfaceShare,
      });
    }
  }
  const qualityGate = {
    passed: failures.length === 0,
    areaBased,
    minKeepFraction: MIN_KEEP_FRACTION,
    minSurfaceShare: MIN_PRIMITIVE_AREA_SHARE,
    failures,
  };
  const primitives = primInfo
    .map((item) => ({
      node: item.node,
      material: item.material,
      category: item.category,
      sourceTris: item.srcTris,
      outputTris: item.outTris,
      keptPct: Number(((item.outTris / Math.max(1, item.srcTris)) * 100).toFixed(1)),
      surfaceShare: item.surfaceShare,
    }))
    .sort((a, b) => b.sourceTris - a.sourceTris);
  const topPrimitives = primitives.slice(0, 10);

  const report = {
    input,
    output,
    bytes,
    mb: Number((bytes / (1024 * 1024)).toFixed(2)),
    sourceTriangles,
    triangles,
    targetTriangles: TARGET_TRIS,
    targetBytes: TARGET_BYTES,
    floorTotal: floorOther,
    qualityGate,
    topPrimitives,
    primitives,
    droppedPrimitives,
    droppedInterior,
    droppedTiny,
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
  if (!qualityGate.passed) {
    log(
      `QUALITY GATE FAILED: ${failures.length} primitive(s) above ` +
        `${MIN_PRIMITIVE_AREA_SHARE * 100}% surface kept <${MIN_KEEP_FRACTION * 100}%`,
    );
    for (const failure of failures) {
      log(
        `  gate: node=${failure.node} material=${failure.material} ` +
          `source=${failure.sourceTris} output=${failure.outputTris} ` +
          `kept=${failure.keptPct}% share=${failure.surfaceShare}`,
      );
    }
    process.exitCode = 1;
  }
  console.log(JSON.stringify(report, null, 2));
}

main().catch((error) => {
  console.error('[iducar-model] FAILED', error);
  process.exit(1);
});
