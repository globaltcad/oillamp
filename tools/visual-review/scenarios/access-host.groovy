about 'Access: this computer', "What a genie's agent may do on the user's computer."

scenario('Nothing allowed')                  { access('host') }
scenario('Reading allowed')                  { access('host'); agentMay('read') }
scenario('Everything allowed, with a checker and the user') { access('host'); agentMay('read change run'); guards('allowlists checker user') }
scenario('Changes not saved yet')            { access('host'); agentMay('read change', true) }
scenario('Awake')                            { awake(); access('host'); agentMay('read') }
