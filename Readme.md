< Local LLM (gemma3) Android Leak Checker with Ollama >
- for korean

1. Download Ollama and gemma3 (4b/12b) gguf file
   - https://ollama.com/
   - https://huggingface.co/
     (ex : gemma-3-4b-it-Q4_K_M.gguf, gemma-3-12b-it-Q4_K_M.gguf)
     
2. Setup Ollama for local model (gemma3)
   - create ModelFile
     > FROM ./<model-file-name.gguf>
   - 'ollama create <<-model-file-name->> -f Modelfile' in terminal
   
4. Start serve (ollama)
   - window (execute ollama app), linux ('ollam serve' in terminal)
     
5. this project build ('./gradlew buildplugin' in terminal)
   - output is zip file in '..\build\distributions'
     
6. Setup plug-in in Android studio
   - install plugin
