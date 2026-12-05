# Measured runtime for NetDiskDirect

Add MeasuredRuntimeController.cs to the existing NetDiskDirect plugin project. In its service registrar, call `services.AddControllers().AddApplicationPart(typeof(MeasuredRuntimeController).Assembly);` alongside the existing filter registration.

Set `NETDISKDIRECT_DEVICE_IDS` in the Jellyfin process environment to a comma-separated list of registered TV device IDs. An empty list denies writes. The controller targets the three cloud STRM archive paths shown in its source. Build against the installed Jellyfin server assemblies and restart the Jellyfin process after installing the plugin.

GET on the measured-runtime endpoint returns 200 with `needsRuntime` for a playable cloud STRM with no duration and 204 otherwise. A registered JellyBeam TV reads the timeline and waits for POST to succeed before starting its native playback-reporting session. Cancellation during the probe leaves viewing history untouched.
