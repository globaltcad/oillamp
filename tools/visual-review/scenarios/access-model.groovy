about 'Access: model', 'The model a genie answers with.'

scenario('The shared model')   { ollamaWith('qwen3:8b'); access('model') }
scenario('A model of its own') { ollamaWith('qwen3:8b'); ownModel(); access('model') }
