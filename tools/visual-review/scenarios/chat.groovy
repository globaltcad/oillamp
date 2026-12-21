about 'Chat', 'A conversation, the composer and the outbox under it.'

def longDraft = '''Please also compare the numbers with last year, and mention the regions that changed the most. Then add a table with one row per region.

Things to keep in mind:
- keep the summary under one page
- use the same colours as the chart
- say where the data is incomplete
- put everything in the outbox'''

scenario('Awake, nothing typed')          { awake(); conversation() }
scenario('Fresh conversation')            { awake() }
scenario('One file in the outbox')        { awake(); conversation(); outbox(1); draft('Tell me a story') }
scenario('Many files in the outbox')      { awake(); conversation(); outbox(16) }
scenario('Attachments on the draft')      { awake(); conversation(); attachments(2); draft('Use these two as well') }
scenario('Long draft')                    { awake(); conversation(); draft(longDraft) }
scenario('Everything at once', sizes: ['420x560', '420x800', '800x900', '1280x520', '1280x800', '1920x1080']) {
    awake(); conversation(); outbox(16); attachments(10); draft(longDraft)
}
scenario('Thinking')                      { thinking(); conversation(); outbox(1) }
scenario('Answering in another conversation') { conversation(); answeringElsewhere() }
scenario('Steps with tools')              { thinking(); toolSteps() }
scenario('Problems in the conversation')  { awake(); problems() }
scenario('Asleep')                        { asleep(); conversation(); outbox(1) }
scenario('Waking')                        { conversation(); waking() }
scenario('Broken')                        { conversation(); broken('podman could not start the sandbox, because its image was removed while it was being unpacked') }
scenario('Desktop beside or under the chat', sizes: ['420x800', '800x900', '1280x800', '1920x1080', '3440x1300']) {
    awake(); conversation(); desktop(); outbox(1); draft('Tell me a story')
}
scenario('The agent asks for permission') { awake(); conversation(); askedToRun('git push origin main') }
scenario('The agent opened a web server') { awake(); conversation(); webServerOpened() }
