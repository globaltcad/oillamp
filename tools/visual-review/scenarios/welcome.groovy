about 'Welcome', 'What a user without genies sees first: the animation, then the settings.'

// The animation runs in real time, so each moment is drawn at one size only.
scenario('Animation, the lamp lights', sizes: ['1280x800'], after: 2) { noGenies() }
scenario('Animation, the genie rises', sizes: ['1280x800'], after: 6) { noGenies() }
scenario('Animation has played', after: 14)                           { noGenies(); ollamaWith() }
scenario('Ollama is there already', after: 14)                        { noGenies(); ollamaWith('qwen3:8b', 'llama3.2:3b') }
