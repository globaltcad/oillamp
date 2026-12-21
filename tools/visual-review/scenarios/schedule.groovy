about 'Schedule', "The jobs a genie does by itself."

scenario('No jobs')                  { awake(); jobs(0); page('schedule') }
scenario('Six jobs')                 { awake(); jobs(6, 8); page('schedule') }
scenario('A job is picked')          { awake(); jobs(6, 8); pickJob(1); page('schedule') }
scenario('Paused')                   { awake(); jobs(3, 2); schedulePaused(); page('schedule') }
scenario('Writing a new job')        { awake(); jobs(3); writeJob(); page('schedule') }
scenario('Writing a weekly job')     { awake(); jobs(3); writeJob(); jobSays('Send me the numbers of the week'); jobRepeats('weekly'); page('schedule') }
scenario('A job could not be added') { awake(); jobs(3); scheduleFails('10 jobs are the most a lamp takes'); page('schedule') }
