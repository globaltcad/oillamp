about 'History', "The saved moments of a genie's home, and its branches."

scenario('Nothing saved yet')   { awake(); moments(0); page('history') }
scenario('A few moments')       { awake(); moments(6); page('history') }
scenario('A moment is picked')  { awake(); moments(12); pickMoment(8); page('history') }
scenario('Two branches')        { awake(); moments(14, true); page('history') }
scenario('Saving')              { awake(); moments(6); saving(); page('history') }
scenario('Saving failed')       { awake(); moments(6); historyFails('no space left on device'); page('history') }
scenario('The whole page', sizes: ['420x2200', '1280x1500']) { awake(); moments(14, true); page('history') }
