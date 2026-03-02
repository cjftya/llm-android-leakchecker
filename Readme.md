< Local LLM (gemma3) Android Leak Checker with Ollama >
- for korean

1. Download Ollama and gemma3 (4b/12b) gguf file
   - https://ollama.com/
   - https://huggingface.co/
     (ex : gemma-3-4b-it-Q4_K_M.gguf)
     
2. Setup Ollama for local model (gemma3)
   
3. Start serve (ollama)
   - window (execute ollama app), linux ('ollam serve' in terminal)
     
4. this project build (./gradlew buildplugin)
   - output is zip file
     
5. Setup plug-in in Android studid
   - install plugin
