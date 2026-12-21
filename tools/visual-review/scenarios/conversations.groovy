about 'Conversations', "The overview of a genie's lamp, and the lists of genies and conversations."

scenario('Overview, asleep')               { asleep(); conversations(3); overview() }
scenario('Overview, awake')                { awake(); conversations(3); overview() }
scenario('No conversation yet')            { awake() ; conversations(0) }
scenario('A few conversations, one forked') { awake(); conversation(); conversations(4) }
scenario('Many conversations and job runs') { awake(); conversation(); conversations(25, 12) }
scenario('Many genies')                    { awake(); conversation(); genies(14); conversations(4) }
