# openhue-api spec defects

Differences between `spec/openhue.yaml` (openhue-api `1.3`) and what a real bridge sends, found by `FixtureRoundTripTest` against the fixture sets in `openhue/testResources/fixtures/<firmware>/` (bridge firmware `1978688000` and `1978827000`).

## Fields the spec is missing

The generated models drop these on decode (`ignoreUnknownKeys`), so a round trip loses them. `openhue/testResources/spec-defects.txt` holds the same list, and the test fails on any loss not in it or on an entry no fixture needs. Every field firmware `1978688000` sends is in `1.3`; these are new in `1978827000`:

| Schema | Field | What the bridge sends |
|---|---|---|
| `DeviceSoftwareUpdateGet` | `last_checked` | local timestamp string, on the bridge's own entry only |
| `DeviceSoftwareUpdateGet` | `number_of_updates_pending` | integer, on the bridge's own entry only |
| `DeviceSoftwareUpdateGet` | `update_pending_progress` | number, on the bridge's own entry only |
| `DeviceSoftwareUpdateGet` | `action_values` | array of action names such as `check_for_update` |
| `DeviceSoftwareUpdateGet` | `install_after_fetch` | string such as `disable` |
| `ZigbeeConnectivityGet` | `network_migration` | object, empty on the recorded bridge |

Two gaps matter for streaming, though no recorded fixture shows them yet, so `spec-defects.txt` cannot list them:

| Schema or path | Field | What the bridge sends |
|---|---|---|
| `EntertainmentConfigurationGet` | `active_streamer` | `ResourceIdentifier` (`rtype: auth_v1`) of the streaming app, present only while `active` (CLIP v2 reference) |
| `GET /auth/v1` | `hue-application-id` response header | the application id of the calling key, read by the hand-written `HueClient.applicationId()` |

## Types the bridge contradicts

A property whose spec type breaks decoding outright is overridden through `freeForm` in `codegen/naming-overrides.yaml` and round-trips losslessly as `JsonObject`. None is needed against `1.3`.

## Resource types the spec has no path for

`/clip/v2/resource` lists a `clip` resource (`{id, type, resources: [rtype...]}`). It decodes to `HueResource.Unknown` with its JSON intact. Its `resources` list also names `behavior_script_formula`, `power_output_configuration`, `private_group`, `private_scene` and `switch_input_configuration`, none of which the spec covers.
