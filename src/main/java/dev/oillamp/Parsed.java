package dev.oillamp;

import sprouts.ValueSet;

/// A command line as [CliCommand#parse] read it: what is asked, and how the terminal is to show it.
record Parsed(CliCommand command, ValueSet<Presentation> presentation) { }
