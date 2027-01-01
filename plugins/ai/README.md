# PixelX AI

Code completion for [PixelX](../..), on the phone, with
[Qwen2.5-Coder 0.5B](https://huggingface.co/Qwen/Qwen2.5-Coder-0.5B) (base, Apache 2.0) running on
[llama.cpp](https://github.com/ggml-org/llama.cpp). PixelX's own small model is in
[`plugins/ai_backup`](../ai_backup); both apps have the same package, so installing one replaces
the other.

The model gets no instructions. It reads facts about the project (as comments), the code before the
cursor and the code after it, in its fill-in-the-middle form, and writes what goes in between.

- The APK is about 400 MB, and installing it needs about twice that.
- It needs an arm64 processor with dot product instructions (most phones since 2018).
- **Build PixelX AI plugin** downloads the 4-bit model
  ([bartowski's conversion](https://huggingface.co/bartowski/Qwen2.5-Coder-0.5B-GGUF)), runs it
  once on the build machine (`tests/Check.java`; the log shows its suggestions) and builds the APK.
- The phone needs an up-to-date PixelX to send the code after the cursor.
