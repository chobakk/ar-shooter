"""Reads the converted .mesh/.anim files back (same layout the game reads) and draws contact sheets as PNG,
so the conversion can be checked by eye without a phone.  python3 tools/preview_assets.py <models dir> <out.png>"""
import io, struct, sys
import numpy as np
from PIL import Image, ImageDraw


def read_mesh(path):
    b = open(path, "rb").read()
    assert b[:4] == b"AMSH"
    _, nv, ni, nj, npng = struct.unpack("<5I", b[4:24]); o = 24 + 24
    f = np.frombuffer(b, "<f4", nv * 8, o).reshape(nv, 8); o += nv * 32
    col = np.frombuffer(b, np.uint8, nv * 4, o).reshape(nv, 4); o += nv * 4
    jnt = np.frombuffer(b, np.uint8, nv * 4, o).reshape(nv, 4); o += nv * 4
    wgt = np.frombuffer(b, np.uint8, nv * 4, o).reshape(nv, 4) / 255.0; o += nv * 4
    idx = np.frombuffer(b, "<u2", ni, o).astype(np.int64); o += ni * 2
    ibm = np.frombuffer(b, "<f4", nj * 12, o).reshape(nj, 3, 4); o += nj * 48
    tex = np.asarray(Image.open(io.BytesIO(b[o:o + npng])).convert("RGB")) if npng else None
    return dict(pos=f[:, :3], nrm=f[:, 3:6], uv=f[:, 6:8], col=col, jnt=jnt, wgt=wgt, idx=idx, ibm=ibm, tex=tex)


def read_anim(path):
    b = open(path, "rb").read()
    assert b[:4] == b"AANM"
    _, nj, nc = struct.unpack("<3I", b[4:16]); o = 16; clips = {}
    for _ in range(nc):
        n = b[o]; name = b[o + 1:o + 1 + n].decode(); o += 1 + n
        fps, frames, loop = struct.unpack("<fIB", b[o:o + 9]); o += 9
        clips[name] = (fps, np.frombuffer(b, "<f2", frames * nj * 12, o).astype(np.float32).reshape(frames, nj, 3, 4))
        o += frames * nj * 12 * 2
    return clips


def mat4(m34):
    m = np.eye(4); m[:3, :] = m34; return m


def skin(mesh, world):
    pal = [mat4(w) @ mat4(i) for w, i in zip(world, mesh["ibm"])]
    p = np.hstack([mesh["pos"], np.ones((len(mesh["pos"]), 1))])
    out = np.zeros((len(p), 3))
    for k in range(4):
        m = np.stack([pal[j] for j in mesh["jnt"][:, k]])
        out += mesh["wgt"][:, k:k + 1] * np.einsum("nij,nj->ni", m, p)[:, :3]
    return out


def draw(mesh, pos, size=220, yaw=215, pitch=12, fit=2.4, centre_y=None):
    a, e = np.radians(yaw), np.radians(pitch)
    Ry = np.array([[np.cos(a), 0, np.sin(a)], [0, 1, 0], [-np.sin(a), 0, np.cos(a)]])
    Rx = np.array([[1, 0, 0], [0, np.cos(e), -np.sin(e)], [0, np.sin(e), np.cos(e)]])
    v = pos @ (Rx @ Ry).T
    cy = (pos[:, 1].max() + pos[:, 1].min()) / 2 if centre_y is None else centre_y
    sc = size / fit
    xs = size / 2 + v[:, 0] * sc; ys = size / 2 - (v[:, 1] - cy) * sc
    img = Image.new("RGB", (size, size), (225, 228, 235)); d = ImageDraw.Draw(img)
    tri = mesh["idx"].reshape(-1, 3)
    depth = v[tri, 2].mean(1)
    n = np.cross(v[tri[:, 1]] - v[tri[:, 0]], v[tri[:, 2]] - v[tri[:, 0]])
    n /= np.maximum(np.linalg.norm(n, axis=1, keepdims=True), 1e-9)
    light = 0.45 + 0.6 * np.clip(n @ np.array([0.3, 0.8, 0.5]) / 1.0, 0, 1)
    for t in np.argsort(depth):
        i = tri[t]
        c = mesh["col"][i[0], :3] / 255.0
        if mesh["tex"] is not None:
            uv = mesh["uv"][i].mean(0); h, w, _ = mesh["tex"].shape
            c = c * mesh["tex"][int(np.clip(uv[1], 0, 0.999) * h), int(np.clip(uv[0] % 1, 0, 0.999) * w)] / 255.0
        c = tuple(int(x) for x in np.clip(c * abs(light[t]) * 255, 0, 255))
        d.polygon([(xs[k], ys[k]) for k in i], fill=c)
    return img


if __name__ == "__main__":
    import glob, os
    d = sys.argv[1]
    clips = read_anim(f"{d}/skeleton.anim")
    rows = []
    for mf in sorted(glob.glob(f"{d}/skel_*.mesh")):
        m = read_mesh(mf); row = []
        for name in ["idle", "walk", "run", "shoot", "slash", "chop", "death", "spawn"]:
            fps, data = clips[name]; f = data[len(data) // 2] if name not in ("death",) else data[-1]
            if name == "spawn": f = data[int(len(data) * 0.3)]
            im = draw(m, skin(m, f), centre_y=1.1, fit=3.0); ImageDraw.Draw(im).text((4, 4), f"{os.path.basename(mf)[5:-5]} {name}", fill="black")
            row.append(im)
        rows.append(row)
    guns = [read_mesh(g) for g in sorted(glob.glob(f"{d}/gun_*.mesh"))]
    W = 220
    sheet = Image.new("RGB", (W * 8, W * (len(rows) + 2)), "white")
    for r, row in enumerate(rows):
        for c, im in enumerate(row): sheet.paste(im, (c * W, r * W))
    for c, g in enumerate(guns):
        sheet.paste(draw(g, g["pos"], yaw=80, pitch=5, fit=1.0), ((c % 8) * W, (len(rows) + c // 8) * W))
    sheet.save(sys.argv[2]); print("saved", sys.argv[2])
