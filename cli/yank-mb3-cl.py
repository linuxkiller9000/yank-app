import os
import sys
import subprocess
import shutil

def check_dependencies():
    missing = []
    if not shutil.which("spotdl"): missing.append("spotdl")
    if not shutil.which("yt-dlp"): missing.append("yt-dlp")
    if not shutil.which("ffmpeg"): missing.append("ffmpeg")
    
    if missing:
        print(f"Error: Missing required tools -> {', '.join(missing)}")
        print("Please install them via pip or winget before running.")
        sys.exit(1)

def main():
    check_dependencies()
    
    print("══ AUDIO DOWNLOADER (BULLETPROOF) ══")
    default_dir = os.path.join(os.path.expanduser("~"), "Music")
    
    save_dir = input(f"Save directory [Default: {default_dir}]: ").strip()
    if not save_dir:
        save_dir = default_dir
    
    os.makedirs(save_dir, exist_ok=True)
    
    urls_input = input("Enter URLs (separated by spaces): ").strip()
    if not urls_input:
        print("No URLs provided. Exiting.")
        return
        
    urls = urls_input.split()
    
    for i, url in enumerate(urls, 1):
        print(f"\n--- [{i}/{len(urls)}] Processing: {url} ---")
        
        if "spotify.com" in url:
            # Try spotdl first
            res = subprocess.run(["spotdl", "download", url, "--output", save_dir])
            if res.returncode != 0:
                print("[!] spotdl failed to resolve track. Attempting direct fallback via yt-dlp...")
                # Fallback: search and download using yt-dlp directly
                fallback_res = subprocess.run([
                    "yt-dlp", f"ytsearch:{url}", 
                    "-x", "--audio-format", "mp3", 
                    "-P", save_dir,
                    "--default-search", "ytsearch"
                ])
                if fallback_res.returncode != 0:
                    print("[-] Fallback also failed for this link.")
        else:
            subprocess.run([
                "yt-dlp", "-x", "--audio-format", "mp3", 
                "-P", save_dir, url
            ])
            
    print("\nAll downloads finished!")

if __name__ == "__main__":
    main()
