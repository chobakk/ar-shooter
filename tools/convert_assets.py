"""Turns the CC0 source models (glTF/GLB) into the small binary files the game loads.

Run on a PC (needs numpy):  python3 tools/convert_assets.py <source folder> app/src/main/assets/models
The source folder holds the downloaded packs, see CREDITS.md for where each one comes from.

Output formats (little endian):
  .mesh  'AMSH' u32 version, u32 verts, u32 indices, u32 joints, u32 pngBytes, f32[6] bounds(min,max)
         f32[verts*8] pos,normal,uv | u8[verts*4] rgba | u8[verts*4] joints | u8[verts*4] weights
         u16[indices] | f32[joints*12] inverse bind (3x4 rows) | png
  .anim  'AANM' u32 version, u32 joints, u32 clips, then per clip:
         u8 nameLen, name, f32 fps, u32 frames, u8 loop, f16[frames*joints*12] joint world matrices (3x4 rows)
Characters are turned to face -Z with their feet at y=0; the game scales them to each enemy's height.
"""
import json, struct, sys, os
import numpy as np

CT = {5120: np.int8, 5121: np.uint8, 5122: np.int16, 5123: np.uint16, 5125: np.uint32, 5126: np.float32}
NC = {"SCALAR": 1, "VEC2": 2, "VEC3": 3, "VEC4": 4, "MAT4": 16}


class Gltf:
    def __init__(self, path):
        self.dir = os.path.dirname(path)
        raw = open(path, "rb").read()
        if raw[:4] == b"glTF":
            jl = struct.unpack("<I", raw[12:16])[0]
            self.j = json.loads(raw[20:20 + jl])
            bl = struct.unpack("<I", raw[20 + jl:24 + jl])[0]
            self.bin = [raw[28 + jl:28 + jl + bl]]
        else:
            self.j = json.loads(raw)
            self.bin = [open(os.path.join(self.dir, b["uri"]), "rb").read() for b in self.j["buffers"]]
        self.nodes = self.j["nodes"]
        self.parent = {c: i for i, n in enumerate(self.nodes) for c in n.get("children", [])}

    def acc(self, i):
        a = self.j["accessors"][i]
        bv = self.j["bufferViews"][a["bufferView"]]
        dt = np.dtype(CT[a["componentType"]]); n = NC[a["type"]]
        off = bv.get("byteOffset", 0) + a.get("byteOffset", 0)
        stride = bv.get("byteStride", 0) or dt.itemsize * n
        buf = self.bin[bv["buffer"]]
        out = np.ndarray((a["count"], n), dt, buf, off, (stride, dt.itemsize)).copy()
        if a.get("normalized"):
            out = out.astype(np.float32) / np.iinfo(dt).max
        return out

    def image(self, mi):
        m = self.j.get("materials", [{}])[mi] if mi is not None else {}
        t = m.get("pbrMetallicRoughness", {}).get("baseColorTexture")
        if t is None: return None
        img = self.j["images"][self.j["textures"][t["index"]]["source"]]
        if "uri" in img: return open(os.path.join(self.dir, img["uri"]), "rb").read()
        bv = self.j["bufferViews"][img["bufferView"]]
        return self.bin[bv["buffer"]][bv.get("byteOffset", 0):bv.get("byteOffset", 0) + bv["byteLength"]]

    def color(self, mi):
        if mi is None: return [1, 1, 1, 1]
        return self.j["materials"][mi].get("pbrMetallicRoughness", {}).get("baseColorFactor", [1, 1, 1, 1])

    def local(self, i, over=None):
        n = self.nodes[i]
        if "matrix" in n and not over:
            return np.array(n["matrix"], np.float64).reshape(4, 4).T
        t, r, s = (over or {}).get("translation", n.get("translation", [0, 0, 0])), \
            (over or {}).get("rotation", n.get("rotation", [0, 0, 0, 1])), (over or {}).get("scale", n.get("scale", [1, 1, 1]))
        return trs(t, r, s)

    def world(self, i, overrides=None):
        m = np.eye(4)
        while i is not None:
            m = self.local(i, (overrides or {}).get(i)) @ m
            i = self.parent.get(i)
        return m


def trs(t, r, s):
    x, y, z, w = r
    R = np.array([[1 - 2 * (y * y + z * z), 2 * (x * y - z * w), 2 * (x * z + y * w)],
                  [2 * (x * y + z * w), 1 - 2 * (x * x + z * z), 2 * (y * z - x * w)],
                  [2 * (x * z - y * w), 2 * (y * z + x * w), 1 - 2 * (x * x + y * y)]])
    M = np.eye(4); M[:3, :3] = R * np.array(s); M[:3, 3] = t
    return M


def sample(g, anim, t):
    """Local TRS overrides for every animated node at time t (linear / step; slerp for rotations)."""
    over = {}
    for ch in anim["channels"]:
        smp = anim["samplers"][ch["sampler"]]
        tgt = ch["target"]; path = tgt["path"]
        if path not in ("translation", "rotation", "scale"): continue
        key = (id(anim), ch["sampler"])
        if key not in _cache: _cache[key] = (g.acc(smp["input"])[:, 0], g.acc(smp["output"]))
        ts, vs = _cache[key]
        if t <= ts[0]: v = vs[0]
        elif t >= ts[-1]: v = vs[-1]
        else:
            k = np.searchsorted(ts, t) - 1
            f = (t - ts[k]) / (ts[k + 1] - ts[k])
            if smp.get("interpolation", "LINEAR") == "STEP": v = vs[k]
            elif path == "rotation":
                a, b = vs[k], vs[k + 1]
                if np.dot(a, b) < 0: b = -b
                v = a * (1 - f) + b * f; v = v / np.linalg.norm(v)
            else: v = vs[k] * (1 - f) + vs[k + 1] * f
        over.setdefault(tgt["node"], {})[path] = list(map(float, v))
    return over


_cache = {}


def write_mesh(path, pos, nrm, uv, col, jnt, wgt, idx, ibm, png):
    lo, hi = pos.min(0), pos.max(0)
    with open(path, "wb") as f:
        f.write(b"AMSH" + struct.pack("<5I", 1, len(pos), len(idx), len(ibm), len(png or b"")))
        f.write(np.concatenate([lo, hi]).astype("<f4").tobytes())
        f.write(np.hstack([pos, nrm, uv]).astype("<f4").tobytes())
        f.write(np.clip(np.round(np.asarray(col) * 255), 0, 255).astype(np.uint8).tobytes())
        f.write(np.asarray(jnt, np.uint8).tobytes())
        w = np.asarray(wgt, np.float64); w = w / np.maximum(w.sum(1, keepdims=True), 1e-9)
        wq = np.round(w * 255).astype(np.int32); wq[:, 0] += 255 - wq.sum(1)
        f.write(wq.astype(np.uint8).tobytes())
        f.write(np.asarray(idx, "<u2").tobytes())
        f.write(np.asarray([m[:3, :].reshape(-1) for m in ibm], "<f4").tobytes())
        if png: f.write(png)
    print(f"  {os.path.basename(path)}: {len(pos)} verts, {len(idx) // 3} tris, {len(ibm)} joints, {os.path.getsize(path) // 1024} KB, size {np.round(hi - lo, 2)}")


def gather_prims(g, mesh_nodes):
    """Yields (node, primitive) for each mesh node given."""
    for ni in mesh_nodes:
        for p in g.j["meshes"][g.nodes[ni]["mesh"]]["primitives"]:
            yield ni, p


# ---------------------------------------------------------------- characters
ROOT_FIX = trs([0, 0, 0], [0, 1, 0, 0], [1, 1, 1])   # turn 180 deg about y: glTF faces +Z, the game wants -Z


def character(g, out, joint_names, attachments, png_override=None, scale=1.0):
    """Skinned mesh using the shared joint list. attachments: [(Gltf, joint name)] rigid props in a hand slot."""
    nodes_by_name = {n["name"]: i for i, n in enumerate(g.nodes)}
    skin = g.j["skins"][0]
    skin_j = [g.nodes[i]["name"] for i in skin["joints"]]
    ibm_src = g.acc(skin["inverseBindMatrices"]).reshape(-1, 4, 4).transpose(0, 2, 1)
    remap = {k: joint_names.index(n) for k, n in enumerate(skin_j) if n in joint_names}
    fix = ROOT_FIX @ np.diag([scale, scale, scale, 1])
    ibm = []
    for n in joint_names:
        if n in skin_j: ibm.append(ibm_src[skin_j.index(n)] @ np.linalg.inv(fix))
        else: ibm.append(np.linalg.inv(fix @ g.world(nodes_by_name[n])))
    P, N, UV, C, J, W, I = [], [], [], [], [], [], []
    png = png_override
    for ni, p in gather_prims(g, [i for i, n in enumerate(g.nodes) if "mesh" in n and "skin" in n]):
        a = p["attributes"]; base = sum(len(x) for x in P)
        pos = g.acc(a["POSITION"]) @ fix[:3, :3].T; P.append(pos); N.append(g.acc(a["NORMAL"]) @ ROOT_FIX[:3, :3].T)
        UV.append(g.acc(a["TEXCOORD_0"]) if "TEXCOORD_0" in a else np.zeros((len(pos), 2)))
        C.append(np.tile(g.color(p.get("material")), (len(pos), 1)))
        jj = g.acc(a["JOINTS_0"]); ww = g.acc(a["WEIGHTS_0"]).astype(np.float64)
        jj2 = np.zeros_like(jj)
        for k in range(4):
            for idx_, src in enumerate(jj[:, k]):
                if ww[idx_, k] > 0:
                    if src not in remap: raise SystemExit(f"joint {skin_j[src]} carries weight but is not in the joint list")
                    jj2[idx_, k] = remap[src]
        J.append(jj2); W.append(ww)
        I.append(g.acc(p["indices"])[:, 0] + base)
        png = png or g.image(p.get("material"))
    # Rigid pieces: weapons from separate files hung on a hand slot, and the model's own unskinned parts
    # (hats, hoods, helmets) that hang off a bone.
    rigid = [(wg, ni, slot, wg.world(ni)) for wg, slot in attachments
             for ni in [i for i, n in enumerate(wg.nodes) if "mesh" in n]]
    rigid += [(g, ni, g.nodes[g.parent[ni]]["name"], np.linalg.inv(g.world(g.parent[ni])) @ g.world(ni))
              for ni, n in enumerate(g.nodes) if "mesh" in n and "skin" not in n]
    for wg, node, slot, M in rigid:
        ji = joint_names.index(slot)
        for ni, p in gather_prims(wg, [node]):
            a = p["attributes"]; base = sum(len(x) for x in P)
            pos = wg.acc(a["POSITION"])
            # Put the prop in bind space of the slot joint so skinning (world * ibm) moves it with the hand.
            bind = np.linalg.inv(ibm[ji])
            ph = np.hstack([pos, np.ones((len(pos), 1))]) @ (bind @ M).T
            P.append(ph[:, :3]); N.append(wg.acc(a["NORMAL"]) @ (bind @ M)[:3, :3].T)
            UV.append(wg.acc(a["TEXCOORD_0"]) if "TEXCOORD_0" in a else np.zeros((len(pos), 2)))
            C.append(np.tile(wg.color(p.get("material")), (len(pos), 1)))
            J.append(np.tile([ji, 0, 0, 0], (len(pos), 1))); W.append(np.tile([1.0, 0, 0, 0], (len(pos), 1)))
            I.append(wg.acc(p["indices"])[:, 0] + base)
    P = np.vstack(P); N = np.vstack(N)
    N /= np.maximum(np.linalg.norm(N, axis=1, keepdims=True), 1e-9)
    write_mesh(out, P, N, np.vstack(UV), np.vstack(C), np.vstack(J), np.vstack(W), np.concatenate(I), ibm, png)


def anims(g, out, joint_names, clips, scale=1.0):
    nodes_by_name = {n["name"]: i for i, n in enumerate(g.nodes)}
    by_name = {a["name"]: a for a in g.j["animations"]}
    fix = ROOT_FIX @ np.diag([scale, scale, scale, 1])
    with open(out, "wb") as f:
        f.write(b"AANM" + struct.pack("<3I", 1, len(joint_names), len(clips)))
        for name, (src, fps, loop) in clips.items():
            a = by_name[src]
            dur = max(float(g.acc(s["input"])[-1, 0]) for s in a["samplers"])
            frames = max(2, int(round(dur * fps)) + 1)
            data = np.zeros((frames, len(joint_names), 12), np.float16)
            for fi in range(frames):
                over = sample(g, a, min(dur, fi / fps))
                for k, n in enumerate(joint_names):
                    data[fi, k] = (fix @ g.world(nodes_by_name[n], over))[:3, :].reshape(-1)
            nb = name.encode()
            f.write(struct.pack("<B", len(nb)) + nb + struct.pack("<fIB", fps, frames, 1 if loop else 0))
            f.write(data.astype("<f2").tobytes())
            print(f"  clip {name:8s} <- {src:32s} {dur:.2f}s {frames} frames")
    print(f"  {os.path.basename(out)}: {os.path.getsize(out) // 1024} KB")


# ---------------------------------------------------------------- guns
def gun(g, out, length, brighten):
    """Static gun: barrel along -Z, centred on x, grip origin near the middle, scaled to `length` metres."""
    P, N, C, I = [], [], [], []
    for ni, p in gather_prims(g, [i for i, n in enumerate(g.nodes) if "mesh" in n]):
        a = p["attributes"]; base = sum(len(x) for x in P)
        M = g.world(ni)
        pos = g.acc(a["POSITION"]); ph = np.hstack([pos, np.ones((len(pos), 1))]) @ M.T
        P.append(ph[:, :3]); N.append(g.acc(a["NORMAL"]) @ M[:3, :3].T)
        c = np.array(g.color(p.get("material")), np.float64)
        c[:3] = 1 - (1 - c[:3]) * (1 - brighten)       # lift the near-black paint so it reads on a camera feed
        C.append(np.tile(c, (len(pos), 1)))
        I.append(g.acc(p["indices"])[:, 0] + base)
    P = np.vstack(P); N = np.vstack(N)
    ext = P.max(0) - P.min(0)
    long_axis = int(np.argmax(ext))
    # Barrel end is the thin end of the long axis: compare cross-section height near both ends.
    lo, hi = P[:, long_axis].min(), P[:, long_axis].max()
    up = 1
    def thickness(sel): return np.ptp(P[sel][:, up]) if sel.any() else 0
    near_lo = P[:, long_axis] < lo + ext[long_axis] * 0.12
    near_hi = P[:, long_axis] > hi - ext[long_axis] * 0.12
    sign = -1.0 if thickness(near_lo) < thickness(near_hi) else 1.0   # +1: barrel at the high end
    R = np.zeros((3, 3)); R[2, long_axis] = -sign; R[1, up] = 1.0
    R[0] = np.cross(R[1], R[2])
    P = P @ R.T; N = N @ R.T
    s = length / ext[long_axis]
    centre = (P.max(0) + P.min(0)) / 2; centre[1] = P[:, 1].max()   # origin at the top of the gun, mid-length
    P = (P - centre) * s
    N /= np.maximum(np.linalg.norm(N, axis=1, keepdims=True), 1e-9)
    n = len(P)
    write_mesh(out, P, N, np.zeros((n, 2)), np.vstack(C), np.zeros((n, 4)), np.tile([1.0, 0, 0, 0], (n, 1)),
               np.concatenate(I), [np.eye(4)], None)


def main(src, dst):
    os.makedirs(dst, exist_ok=True)
    kk = os.path.join(src, "KayKit-Character-Pack-Skeletons-1.0/addons/kaykit_character_pack_skeletons")
    ch = lambda n: Gltf(f"{kk}/Characters/gltf/Skeleton_{n}.glb")
    prop = lambda n: Gltf(f"{kk}/Assets/gltf/Skeleton_{n}.gltf")
    minion = ch("Minion")
    # Joints that move skin, plus the two hand slots the weapons hang from.
    used = set()
    for n in ["Minion", "Rogue", "Warrior", "Mage"]:
        g = ch(n); sj = [g.nodes[i]["name"] for i in g.j["skins"][0]["joints"]]
        for ni, p in gather_prims(g, [i for i, x in enumerate(g.nodes) if "mesh" in x and "skin" in x]):
            jj = g.acc(p["attributes"]["JOINTS_0"]); ww = g.acc(p["attributes"]["WEIGHTS_0"])
            used |= {sj[j] for j in np.unique(jj[ww > 0])}
    skin_order = [minion.nodes[i]["name"] for i in minion.j["skins"][0]["joints"]]
    joints = [n for n in skin_order if n in used or n.startswith("handslot")]
    print("joints:", len(joints), joints)
    SCALE = 1.0
    character(minion, f"{dst}/skel_minion.mesh", joints, [(prop("Crossbow"), "handslot.r")], scale=SCALE)
    character(ch("Rogue"), f"{dst}/skel_rogue.mesh", joints, [(prop("Blade"), "handslot.r"), (prop("Blade"), "handslot.l")], scale=SCALE)
    character(ch("Warrior"), f"{dst}/skel_warrior.mesh", joints, [(prop("Axe"), "handslot.r"), (prop("Shield_Large_A"), "handslot.l")], scale=SCALE)
    character(ch("Mage"), f"{dst}/skel_mage.mesh", joints, [(prop("Staff"), "handslot.r")], scale=SCALE)
    character(ch("Rogue"), f"{dst}/skel_guard.mesh", joints, [(prop("Blade"), "handslot.r"), (prop("Shield_Large_B"), "handslot.l")], scale=SCALE)
    character(minion, f"{dst}/skel_zombie.mesh", joints, [], scale=SCALE)   # bare-handed; the game tints it green
    anims(minion, f"{dst}/skeleton.anim", joints, {
        "idle": ("Idle_Combat", 15, True),
        "walk": ("Walking_D_Skeletons", 20, True),
        "run": ("Running_A", 20, True),
        "shoot": ("1H_Ranged_Shoot", 20, False),
        "cast": ("Spellcast_Shoot", 20, False),
        "slash": ("Dualwield_Melee_Attack_Slice", 20, False),
        "chop": ("1H_Melee_Attack_Jump_Chop", 20, False),
        "punch": ("Unarmed_Melee_Attack_Punch_A", 20, False),
        "hit": ("Hit_A", 20, False),
        "death": ("Death_C_Skeletons", 20, False),
        "spawn": ("Spawn_Ground_Skeletons", 20, False),
    }, scale=SCALE)
    q = os.path.join(src, "shooter-asset-library/assets/weapons")
    gun(Gltf(f"{q}/q-guns50-assaultrifle2-1.glb"), f"{dst}/gun_rifle.mesh", 0.62, 0.22)
    gun(Gltf(f"{q}/q-guns50-pistol-1.glb"), f"{dst}/gun_pistol.mesh", 0.19, 0.22)
    gun(Gltf(f"{q}/q-guns50-shotgun-shortstock.glb"), f"{dst}/gun_shotgun.mesh", 0.66, 0.22)
    gun(Gltf(f"{q}/q-guns50-submachinegun-2.glb"), f"{dst}/gun_smg.mesh", 0.48, 0.22)
    gun(Gltf(f"{q}/q-guns50-assaultrifle-4.glb"), f"{dst}/gun_marksman.mesh", 0.75, 0.22)
    gun(Gltf(f"{q}/q-guns50-sniperrifle-1.glb"), f"{dst}/gun_sniper.mesh", 0.95, 0.22)
    gun(Gltf(f"{q}/q-guns50-assaultrifle2-4.glb"), f"{dst}/gun_lmg.mesh", 0.8, 0.22)
    gun(Gltf(f"{q}/k-weapon-rocketlauncher.glb"), f"{dst}/gun_launcher.mesh", 0.9, 0.0)   # Kenney Weapon Pack


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
