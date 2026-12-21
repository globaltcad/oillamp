about 'Access: other chat apps', 'Whether other chat apps may talk to a genie, over AG-UI.'

scenario('Off')               { access('agui') }
scenario('On this computer')  { access('agui'); otherApps('local') }
scenario('From anywhere')     { access('agui'); otherApps('anywhere') }
scenario('Open to a network') { access('agui'); otherApps('open') }
scenario('The whole page', sizes: ['420x1300']) { access('agui'); otherApps('open') }
