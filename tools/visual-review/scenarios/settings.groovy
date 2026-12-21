about 'Settings', 'The settings every genie shares: the model, the language and the tone.'

scenario('Ollama not installed')         { ollamaWith(); page('settings') }
scenario('Ollama ready')                 { ollamaWith('genies/qwen3:8b', 'qwen3:8b'); page('settings') }
scenario('Ollama downloads a model')     { ollamaWith('llama3.2:3b'); ollamaDownloading('qwen3:8b', 0.42d); page('settings') }
scenario('Ollama could not be set up')   { ollamaWith(); ollamaFails('the connection was closed after 1.2 GB'); page('settings') }
scenario('Advanced, Eden AI')            { ollamaWith(); modelFrom('eden ai'); page('settings') }
scenario('Advanced, a server elsewhere') { ollamaWith(); modelFrom('elsewhere'); page('settings') }
scenario('The whole page', sizes: ['420x1900', '1280x1500']) { ollamaWith(); page('settings') }
