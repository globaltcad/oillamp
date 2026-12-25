about 'Access: web', "Where a genie's sandbox may connect to, and which of its web servers can be visited."

scenario('As it comes')             { access('web') }
scenario('Four rules')              { access('web'); networkRules(4) }
scenario('Closed but for one rule') { access('web'); networkClosed(); networkRules(1) }
scenario('The whole page', sizes: ['420x1900', '1280x1500']) { access('web'); networkRules(4) }
