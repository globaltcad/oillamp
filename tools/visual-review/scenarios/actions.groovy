about 'Actions', "What can be done with a genie's lamp."

scenario('Asleep') { asleep(); page('actions') }
scenario('Waking') { waking(); page('actions') }
scenario('Awake')  { awake(); page('actions') }
scenario('Broken') { broken('podman could not start the sandbox'); page('actions') }
scenario('The whole page', sizes: ['420x2400', '1280x1500']) { asleep(); page('actions') }
