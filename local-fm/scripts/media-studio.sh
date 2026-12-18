#!/data/data/com.termux/files/usr/bin/env bash
set -u

JOB_FILE="${1:-}"
if [ -z "$JOB_FILE" ] || [ ! -f "$JOB_FILE" ]; then
  echo "ERR: Thieu file job"
  exit 1
fi

STATUS_FILE="${JOB_FILE%.json}.status"
LOG_FILE="${JOB_FILE%.json}.log"

write_status() {
  local st="$1" pct="$2" msg="$3" outp="${4:-}"
  printf 'STATE=%s\nPCT=%s\nMSG=%s\nOUT=%s\nTS=%s\n' "$st" "$pct" "$msg" "$outp" "$(date +%s)" > "${STATUS_FILE}.tmp" && mv "${STATUS_FILE}.tmp" "$STATUS_FILE"
}

write_status "RUNNING" "2" "Đang khởi tạo FFmpeg 9.1..." ""

python3 - "$JOB_FILE" "$STATUS_FILE" "$LOG_FILE" <<'PYEOF'
import json
import os
import shlex
import subprocess
import sys
import time

job_file, status_file, log_file = sys.argv[1], sys.argv[2], sys.argv[3]

def set_status(state, pct, msg, out_path=""):
    tmp = status_file + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        f.write(f"STATE={state}\nPCT={int(max(0, min(100, pct)))}\nMSG={msg}\nOUT={out_path}\nTS={int(time.time())}\n")
    os.replace(tmp, status_file)

def probe_duration_sec(path):
    try:
        r = subprocess.run(
            ["ffprobe", "-v", "error", "-show_entries", "format=duration",
             "-of", "default=noprint_wrappers=1:nokey=1", path],
            capture_output=True, text=True, timeout=15
        )
        return max(0.0, float(r.stdout.strip()))
    except Exception:
        return 0.0

def parse_time_sec(s):
    s = (s or "").strip()
    if not s:
        return None
    parts = s.split(":")
    try:
        if len(parts) == 1:
            return float(parts[0])
        if len(parts) == 2:
            return int(parts[0]) * 60 + float(parts[1])
        if len(parts) == 3:
            return int(parts[0]) * 3600 + int(parts[1]) * 60 + float(parts[2])
    except Exception:
        return None
    return None

def build_atempo_chain(speed):
    chain = []
    v = float(speed)
    while v > 2.0:
        chain.append("atempo=2.0")
        v /= 2.0
    while v < 0.5:
        chain.append("atempo=0.5")
        v /= 0.5
    if abs(v - 1.0) > 0.01:
        chain.append(f"atempo={v:.3f}")
    return chain

def fx_lvl(levels, key, default=70.0):
    try:
        return max(10.0, min(100.0, float(levels.get(key, default)))) / 100.0
    except Exception:
        return default / 100.0

def build_audio_filters(job, target_dur):
    af = []
    fx = set(job.get("fx", []))
    levels = job.get("fx_levels", {}) or {}
    speed = float(job.get("speed", 1.0))
    vol = float(job.get("volume", 1.0))
    fade_in = float(job.get("fade_in", 0.0))
    fade_out = float(job.get("fade_out", 0.0))

    if "denoise" in fx:
        lv = fx_lvl(levels, "denoise", 70)
        nf = int(-12 - lv * 28)
        af.append(f"afftdn=nf={nf}")
    if "vocal" in fx:
        lv = fx_lvl(levels, "vocal", 70)
        g = round(1.5 + lv * 5.5, 2)
        af.append(f"highpass=f=120,equalizer=f=2800:width_type=h:width=1600:g={g}")
    if "bass" in fx:
        lv = fx_lvl(levels, "bass", 70)
        g = round(2.0 + lv * 10.0, 2)
        af.append(f"bass=g={g}:f=95:w=0.6")
    if "reverb" in fx:
        lv = fx_lvl(levels, "reverb", 70)
        d1 = round(0.15 + lv * 0.45, 2)
        d2 = round(0.10 + lv * 0.35, 2)
        af.append(f"aecho=0.8:0.88:55|90:{d1}|{d2}")
    if "8d" in fx:
        lv = fx_lvl(levels, "8d", 70)
        hz = round(0.08 + lv * 0.22, 3)
        amt = round(0.35 + lv * 0.60, 2)
        af.append(f"apulsator=hz={hz}:amount={amt}")
    if "slowed_reverb" in fx:
        lv = fx_lvl(levels, "slowed_reverb", 70)
        rate = round(0.95 - lv * 0.15, 3)
        dec = round(0.20 + lv * 0.35, 2)
        af.append(f"asetrate=44100*{rate},aresample=44100,aecho=0.8:0.9:70|120:{dec}|{round(dec*0.7,2)}")
    if "nightcore" in fx:
        lv = fx_lvl(levels, "nightcore", 70)
        rate = round(1.08 + lv * 0.22, 3)
        af.append(f"asetrate=44100*{rate},aresample=44100")

    if abs(speed - 1.0) > 0.01:
        af.extend(build_atempo_chain(speed))
    if abs(vol - 1.0) > 0.01:
        af.append(f"volume={vol:.2f}")
    if "loudnorm" in fx:
        lv = fx_lvl(levels, "loudnorm", 70)
        target_i = round(-18.0 + lv * 6.0, 1)
        af.append(f"loudnorm=I={target_i}:TP=-1.5:LRA=11")

    if fade_in > 0.05:
        af.append(f"afade=t=in:st=0:d={fade_in:.2f}")
    if fade_out > 0.05 and target_dur > fade_out + 0.1:
        st_out = max(0.0, target_dur - fade_out)
        af.append(f"afade=t=out:st={st_out:.2f}:d={fade_out:.2f}")
    return af

def run_ffmpeg_with_progress(cmd, total_dur_sec, out_path):
    full_cmd = ["ffmpeg", "-y", "-hide_banner", "-nostats", "-progress", "pipe:1"] + cmd
    with open(log_file, "w", encoding="utf-8") as lf:
        lf.write("CMD: " + " ".join(shlex.quote(x) for x in full_cmd) + "\n")
        proc = subprocess.Popen(full_cmd, stdout=subprocess.PIPE, stderr=lf, text=True, bufsize=1)
        last_pct = 5
        for line in proc.stdout:
            line = line.strip()
            if line.startswith("out_time_us=") or line.startswith("out_time_ms="):
                try:
                    us = int(line.split("=", 1)[1])
                    cur_s = us / 1_000_000.0
                    if total_dur_sec > 0.2:
                        pct = int(min(97, max(5, (cur_s / total_dur_sec) * 95 + 2)))
                        if pct != last_pct:
                            last_pct = pct
                            set_status("RUNNING", pct, f"Đang xử lý... {pct}%", "")
                except Exception:
                    pass
        rc = proc.wait()
        return rc

try:
    with open(job_file, "r", encoding="utf-8") as f:
        job = json.load(f)

    mode = job.get("mode", "extract_mp3")
    inputs = job.get("inputs", [])
    out_path = job.get("output", "")
    if not inputs or not out_path:
        raise RuntimeError("Thiếu tệp đầu vào hoặc đường dẫn xuất")
    os.makedirs(os.path.dirname(out_path), exist_ok=True)

    start_s = parse_time_sec(job.get("start", ""))
    end_s = parse_time_sec(job.get("end", ""))
    in0 = inputs[0]
    in_dur = probe_duration_sec(in0)
    target_dur = in_dur
    if start_s is not None and end_s is not None and end_s > start_s:
        target_dur = end_s - start_s
    elif start_s is not None and in_dur > start_s:
        target_dur = in_dur - start_s
    elif end_s is not None and end_s > 0:
        target_dur = min(in_dur, end_s) if in_dur > 0 else end_s

    cmd = []
    if mode == "preview":
        edge = str(job.get("preview_edge", "start"))
        seg_start = start_s if (start_s is not None and start_s > 0) else 0.0
        seg_end = end_s if (end_s is not None and end_s > seg_start) else in_dur
        if seg_end <= seg_start:
            seg_end = seg_start + 10.0
        if edge == "end":
            p_start = max(seg_start, seg_end - 10.0)
            prev_dur = max(0.5, min(10.0, seg_end - p_start))
        else:
            p_start = seg_start
            prev_dur = max(0.5, min(10.0, seg_end - p_start))
        if p_start > 0.01:
            cmd += ["-ss", f"{p_start:.3f}"]
        cmd += ["-i", in0, "-t", f"{prev_dur:.3f}", "-vn"]
        af = build_audio_filters(job, prev_dur)
        if af:
            cmd += ["-af", ",".join(af)]
        cmd += ["-c:a", "libmp3lame", "-b:a", "128k", out_path]
        target_dur = prev_dur

    elif mode == "extract_mp3":
        bitrate = str(job.get("mp3_bitrate", "320k"))
        if start_s is not None:
            cmd += ["-ss", f"{start_s:.3f}"]
        cmd += ["-i", in0]
        if end_s is not None:
            if start_s is not None and end_s > start_s:
                cmd += ["-t", f"{end_s - start_s:.3f}"]
            elif end_s > 0:
                cmd += ["-t", f"{end_s:.3f}"]
        af = build_audio_filters(job, target_dur)
        cmd += ["-vn"]
        if af:
            cmd += ["-af", ",".join(af)]
        cmd += ["-c:a", "libmp3lame", "-b:a", bitrate, out_path]

    elif mode == "edit_media":
        is_audio = bool(job.get("is_audio", False))
        fast_copy = bool(job.get("fast_copy", False))
        af = build_audio_filters(job, target_dur)
        if start_s is not None:
            cmd += ["-ss", f"{start_s:.3f}"]
        cmd += ["-i", in0]
        if end_s is not None:
            if start_s is not None and end_s > start_s:
                cmd += ["-t", f"{end_s - start_s:.3f}"]
            elif end_s > 0:
                cmd += ["-t", f"{end_s:.3f}"]
        if fast_copy and not af:
            cmd += ["-c", "copy", out_path]
        elif is_audio:
            bitrate = str(job.get("mp3_bitrate", "192k"))
            if af:
                cmd += ["-af", ",".join(af)]
            cmd += ["-c:a", "libmp3lame", "-b:a", bitrate, out_path]
        else:
            if af:
                cmd += ["-af", ",".join(af)]
            speed = float(job.get("speed", 1.0))
            if abs(speed - 1.0) > 0.01:
                cmd += ["-vf", f"setpts={1.0/speed:.4f}*PTS", "-c:v", "libx264", "-preset", "veryfast", "-crf", "22"]
            else:
                cmd += ["-c:v", "copy"]
            cmd += ["-c:a", "aac", "-b:a", "192k", out_path]

    elif mode == "merge":
        is_audio = bool(job.get("is_audio", True))
        total_dur = sum(probe_duration_sec(p) for p in inputs)
        target_dur = total_dur
        list_file = job_file + ".concat.txt"
        with open(list_file, "w", encoding="utf-8") as cf:
            for p in inputs:
                esc = p.replace("'", "'\\''")
                cf.write(f"file '{esc}'\n")
        cmd += ["-f", "concat", "-safe", "0", "-i", list_file]
        af = build_audio_filters(job, target_dur)
        if is_audio:
            if af:
                cmd += ["-af", ",".join(af), "-c:a", "libmp3lame", "-b:a", str(job.get("mp3_bitrate", "192k"))]
            else:
                cmd += ["-c:a", "libmp3lame", "-b:a", str(job.get("mp3_bitrate", "192k"))]
        else:
            if af:
                cmd += ["-af", ",".join(af), "-c:v", "copy", "-c:a", "aac", "-b:a", "192k"]
            else:
                cmd += ["-c", "copy"]
        cmd += [out_path]

    elif mode == "compress":
        media_kind = job.get("media_kind", "video")
        preset = job.get("compress_preset", "high")
        if media_kind == "image":
            from PIL import Image, ImageOps
            q = int(job.get("img_quality", 88 if preset == "high" else (78 if preset == "balanced" else 65)))
            max_w = int(job.get("max_width", 0))
            set_status("RUNNING", 35, "Đang nén ảnh sạch bằng Pillow...", "")
            with Image.open(in0) as im:
                im = ImageOps.exif_transpose(im)
                if max_w > 0 and im.width > max_w:
                    new_h = max(1, int(round(im.height * (max_w / float(im.width)))))
                    im = im.resize((max_w, new_h), Image.Resampling.LANCZOS)
                ext_out = os.path.splitext(out_path)[1].lower()
                if ext_out == ".webp":
                    if im.mode not in ("RGB", "RGBA"):
                        im = im.convert("RGBA")
                    im.save(out_path, format="WEBP", quality=q, method=6)
                elif ext_out == ".png":
                    if preset == "compact" or q < 75:
                        if im.mode not in ("RGB", "RGBA"):
                            im = im.convert("RGBA")
                        im = im.quantize(colors=256, method=Image.Quantize.FASTOCTREE)
                    im.save(out_path, format="PNG", optimize=True, compress_level=9)
                else:
                    if im.mode in ("RGBA", "LA", "P"):
                        bg = Image.new("RGB", im.size, (255, 255, 255))
                        rgba = im.convert("RGBA")
                        bg.paste(rgba, mask=rgba.split()[-1])
                        im = bg
                    elif im.mode != "RGB":
                        im = im.convert("RGB")
                    im.save(out_path, format="JPEG", quality=q, optimize=True, progressive=True)
            in_sz = os.path.getsize(in0) if os.path.isfile(in0) else 0
            out_sz = os.path.getsize(out_path)
            ratio = f" ({out_sz/1024/1024:.2f}MB)" if out_sz >= 1024 * 1024 else f" ({out_sz/1024:.1f}KB)"
            if in_sz > 0:
                saved = max(0, int(round((1.0 - out_sz / in_sz) * 100)))
                ratio += f" • giảm {saved}%"
            set_status("DONE", 100, f"Hoàn tất{ratio}", out_path)
            sys.exit(0)
        elif media_kind == "audio":
            br = str(job.get("mp3_bitrate", "192k" if preset == "high" else ("128k" if preset == "balanced" else "96k")))
            cmd += ["-i", in0, "-vn", "-c:a", "libmp3lame", "-b:a", br, out_path]
        else:
            crf = int(job.get("video_crf", 20 if preset == "high" else (25 if preset == "balanced" else 30)))
            vcodec = job.get("video_codec", "libx264")
            max_h = int(job.get("max_height", 0))
            cmd += ["-i", in0]
            if max_h > 0:
                cmd += ["-vf", f"scale=-2:'min({max_h},ih)'"]
            cmd += ["-c:v", vcodec, "-preset", "veryfast", "-crf", str(crf), "-c:a", "aac", "-b:a", "128k", "-movflags", "+faststart", out_path]
    else:
        raise RuntimeError(f"Mode không hỗ trợ: {mode}")

    set_status("RUNNING", 5, "Đang xử lý bằng FFmpeg 9.1...", "")
    rc = run_ffmpeg_with_progress(cmd, target_dur, out_path)
    if rc == 0 and os.path.isfile(out_path) and os.path.getsize(out_path) > 0:
        in_sz = os.path.getsize(in0) if os.path.isfile(in0) else 0
        out_sz = os.path.getsize(out_path)
        ratio = f" ({out_sz/1024/1024:.2f}MB)" if out_sz >= 1024 * 1024 else f" ({out_sz/1024:.1f}KB)"
        if mode == "compress" and in_sz > 0:
            saved = max(0, int(round((1.0 - out_sz / in_sz) * 100)))
            ratio += f" • giảm {saved}%"
        set_status("DONE", 100, f"Hoàn tất{ratio}", out_path)
    else:
        err_tail = ""
        if os.path.isfile(log_file):
            with open(log_file, "r", encoding="utf-8", errors="ignore") as lf:
                lines = [x.strip() for x in lf.readlines() if x.strip()]
                err_tail = lines[-1][:140] if lines else ""
        set_status("ERROR", 0, f"FFmpeg lỗi (rc={rc}): {err_tail}", "")
        sys.exit(1)
except Exception as e:
    set_status("ERROR", 0, f"Lỗi: {e}", "")
    sys.exit(1)
PYEOF
