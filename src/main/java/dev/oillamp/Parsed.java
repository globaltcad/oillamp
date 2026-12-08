package dev.oillamp;

import dev.cli.CliCommand;
import sprouts.ValueSet;

/// A command line as [CliCommandParserUtil#parse] read it: what is asked, and how the terminal is to show it.
record Parsed(dev.cli.CliCommand command, ValueSet<Presentation> presentation) { }
