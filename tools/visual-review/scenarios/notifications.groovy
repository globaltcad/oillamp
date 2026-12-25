about 'Notifications', 'What the lamp asked or told the user.'

scenario('None')                { awake(); page('notifications') }
scenario('One of each kind')    { awake(); webServerOpened(); toldAlready(); page('notifications') }
scenario('A question waits')    { awake(); toldAlready(); askedToRun('git push origin main'); page('notifications') }
scenario('Many')                { awake(); toldAlready(10); page('notifications') }
