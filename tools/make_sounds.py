"""Cuts, levels and encodes the game's sound effects from the CC0 source packs (see CREDITS.md).
Needs ffmpeg and numpy.  python3 tools/make_sounds.py <sounds source folder> app/src/main/assets/sfx
The ambience loop is generated here (filtered noise), not taken from any pack."""
import glob, os, subprocess, sys
import numpy as np

RATE = 44100


def load(path):
    raw = subprocess.run(["ffmpeg", "-v", "error", "-i", path, "-ac", "1", "-ar", str(RATE), "-f", "f32le", "-"],
                         capture_output=True, check=True).stdout
    return np.frombuffer(raw, np.float32).copy()


def trim(x, max_s, fade_s=0.05, thresh=0.02):
    on = np.argmax(np.abs(x) > thresh * np.abs(x).max())
    x = x[max(0, on - int(0.002 * RATE)):][: int(max_s * RATE)]
    n = min(len(x), int(fade_s * RATE))
    x[-n:] *= np.linspace(1, 0, n) ** 2
    return x


def level(x, peak_db):
    return x / max(np.abs(x).max(), 1e-6) * 10 ** (peak_db / 20)


def save(x, path, q=4):
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "f32le", "-ar", str(RATE), "-ac", "1", "-i", "-",
                    "-c:a", "libvorbis", "-q:a", str(q), path], input=x.astype(np.float32).tobytes(), check=True)


def main(src, dst):
    os.makedirs(dst, exist_ok=True)
    for f in glob.glob(f"{dst}/*.ogg"): os.remove(f)
    S = lambda p: os.path.join(src, p)
    plan = {
        # name: [(file, max seconds, peak dB)]
        "rifle": [(S("firearms/AR-15/D_32P.wav"), 0.55, -1), (S("firearms/AR-15/D_24P.wav"), 0.55, -1.5)],
        "pistol": [(S("firearms/Walther PPQ/X_39P.wav"), 0.5, -1.5), (S("firearms/Walther PPQ/X_31P.wav"), 0.5, -2)],
        "sniper": [(S("firearms/Savage 10 .300 Blackout/T_27P.wav"), 1.0, -0.5)],
        "lmg": [(S("firearms/AK-47/C_28P.wav"), 0.5, -1), (S("firearms/AK-47/C_31P.wav"), 0.5, -1.5)],
        "launcher": [(S("scifi/Audio/thrusterFire_00{0}.ogg".format(i)), 0.8, -2) for i in range(2)],
        "shotgun": [(S("firearms/Nova/O_21P.wav"), 0.9, -0.5), (S("firearms/Nova/O_17P.wav"), 0.9, -1)],
        "empty": [(S("rpg/OGG/metalClick.ogg"), 0.2, -8)],
        "hit": [(S(f"impact/Audio/impactPunch_medium_00{i}.ogg"), 0.3, -5) for i in range(3)],
        "head": [(S(f"impact/Audio/impactMining_00{i}.ogg"), 0.4, -3) for i in range(2)],
        "kill": [(S(f"impact/Audio/impactWood_heavy_00{i}.ogg"), 0.6, -3) for i in range(3)],
        "hurt": [(S(f"impact/Audio/impactPunch_heavy_00{i}.ogg"), 0.4, -2) for i in range(2)],
        "warn": [(S(f"rpg/OGG/drawKnife{i}.ogg"), 0.6, -2) for i in (1, 2, 3)],
        "spawn": [(S(f"scifi/Audio/lowFrequency_explosion_00{i}.ogg"), 1.2, -4) for i in range(2)],
        "step": [(S(f"impact/Audio/footstep_concrete_00{i}.ogg"), 0.3, -10) for i in range(4)],
        "drone": [(S("scifi/Audio/laserSmall_000.ogg"), 0.4, -6)],
        "airstrike": [(S(f"scifi/Audio/explosionCrunch_00{i}.ogg"), 1.5, -1) for i in range(2)],
        "levelup": [(S("voice/Male/level_up.ogg"), 2, -2)],
        "streak": [(S("voice/Male/power_up.ogg"), 2, -2)],
        "wave": [(S("voice/Male/war_go_go_go.ogg"), 2, -2)],
        "down": [(S("voice/Male/war_medic.ogg"), 2, -2)],
        "cleared": [(S("voice/Male/war_target_destroyed.ogg"), 2, -2)],
    }
    for name, items in plan.items():
        for i, (f, dur, db) in enumerate(items):
            files = glob.glob(f)
            if not files: raise SystemExit(f"missing {f}")
            save(level(trim(load(files[0]), dur), db), f"{dst}/{name}_{i + 1}.ogg")
    # Reload: magazine out, short pause, magazine in.
    click = trim(load(S("rpg/OGG/metalClick.ogg")), 0.25); latch = trim(load(S("rpg/OGG/metalLatch.ogg")), 0.4)
    save(level(np.concatenate([click, np.zeros(int(0.35 * RATE), np.float32), latch]), -4), f"{dst}/reload_1.ogg")
    # Ambience: 12 s of slow, low wind with a faint drone; loops without a seam because both ends fade into the same noise.
    rng = np.random.default_rng(3)
    n = 12 * RATE
    white = rng.standard_normal(n + RATE)
    wind = np.convolve(white, np.ones(220) / 220, "same")              # low-pass
    gust = 0.55 + 0.45 * np.sin(np.linspace(0, 2 * np.pi * 3, n + RATE) + 1.3) * np.sin(np.linspace(0, 2 * np.pi * 2, n + RATE))
    x = wind * gust
    t = np.arange(n + RATE) / RATE
    x += 0.15 * np.sin(2 * np.pi * 55 * t) * (0.6 + 0.4 * np.sin(2 * np.pi * t / 6))
    head, body = x[:RATE], x[RATE:]
    body[-RATE:] = body[-RATE:] * np.linspace(1, 0, RATE) + head * np.linspace(0, 1, RATE)   # crossfade the seam
    save(level(body, -12), f"{dst}/ambience_1.ogg", q=1)
    total = sum(os.path.getsize(f) for f in glob.glob(f"{dst}/*.ogg"))
    print(len(glob.glob(f"{dst}/*.ogg")), "files,", total // 1024, "KB")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
