# SponsorBlock in-player action

## Placement

| Player | Anchor |
| --- | --- |
| Windows Theater and fullscreen | Lower right, above the seek bar |
| Android phone portrait and fullscreen | Lower right, inside the video and above the seek bar |
| Android TV | Top right, inside the video |

Reserve clearance for the transport, captions, and system insets. Keep the overlay separate from fading transport controls so it remains actionable while the transport is hidden. On TV, make the pill reachable by D-pad with a visible focus indicator; do not steal focus from active transport controls when it appears. The current Living Room shell does not play video, so the TV placement is a requirement for its eventual player, not a control on the browse screens.

## Action and timeline

Use one rounded action button, not a category heading plus a generic button. Use a skip-next icon with an action label such as **Skip sponsor**; after a skip, use an undo icon and **Undo skip**. The text is the accessible name; the icon is decorative. Keep the category colors in the seek track itself, with the chapter gaps, thumb, and existing seek interaction intact.

Undo seeks to the native playback position sampled immediately before the jump for either a manual or automatic SponsorBlock skip. Do not seek to the beginning of the segment unless that was the actual pre-skip position. Restoring playback inside the skipped segment must not immediately trigger another skip.
