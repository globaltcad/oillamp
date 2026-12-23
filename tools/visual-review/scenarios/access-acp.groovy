about 'Access: code editors', 'What an editor that works with a genie over ACP may do.'

scenario('As it is at first')   { access('acp') }
scenario('Everything allowed')  { access('acp'); editors('all') }
scenario('No editors')          { access('acp'); editors('none') }
scenario('Awake')               { awake(); access('acp') }
scenario('The whole page', sizes: ['420x1500', '700x1100', '2560x1200']) { access('acp'); editors('all') }
