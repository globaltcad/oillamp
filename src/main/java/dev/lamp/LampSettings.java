package dev.lamp;

/// The settings of a lamp that an application's settings pages read and write, as the lamp's
/// `oillamp.toml`, the user-wide file and the defaults give them together: what
/// [dev.cli.CliCommand.Config.ShowEffective] and [dev.cli.CliCommand.Config.Apply] answer with.
///
/// @param hostAccess          what the agent may do on the host
/// @param web                 which web servers inside the sandbox the host's browser may open
/// @param autosave            when oillamp saves the lamp by itself
/// @param historyMaxGrowthGb  how far the lamp's history may grow beyond its first snapshot, in GB of
///                            1024³ bytes, on all branches together; past it each save deletes
///                            the snapshots saved longest ago, and 0 never deletes one
public record LampSettings(Lamp.HostAccess hostAccess, Lamp.Web web, Lamp.Autosave autosave, double historyMaxGrowthGb) {}
