# openhue-api 1.2 spec defects

Differences between `spec/openhue.yaml` (openhue-api `1.2`) and what a real bridge sends, found by `FixtureRoundTripTest` against the fixtures in `openhue/testResources/fixtures/1978688000/` (bridge firmware `1978688000`). openhue-api #48 to #51 fix every entry except the `clip` resource types.

## Fields the spec is missing

The generated models drop these on decode (`ignoreUnknownKeys`), so a round trip loses them. `openhue/testResources/spec-defects.txt` holds the same list, and the test fails on any loss not in it or on an entry no fixture needs.

| Schema | Field | What the bridge sends |
|---|---|---|
| `BehaviorScriptGet` | `supported_features` | array of feature names such as `style_sunrise`, empty on some scripts |
| `BehaviorScriptGet` | `max_number_instances` | integer |
| `EntertainmentGet` | `renderer_reference` | `ResourceIdentifier` of the rendering light |
| `EntertainmentGet` | `equalizer` | boolean |
| `EntertainmentConfigurationGet` | `name` | string, beside `metadata.name` |
| `EntertainmentConfigurationGet` | `locations.service_locations[].equalization_factor` | number |
| `EntertainmentConfigurationGet` | `locations.service_locations[].position` | `{x, y, z}`, beside the spec's `positions` array |
| `GeolocationGet` | `sun_today` | `{sunset_time, day_type}` |
| `GroupedLightGet` | `color` | object (empty on every recorded group) |
| `GroupedLightGet` | `color_temperature` | object (empty on every recorded group) |
| `GroupedLightGet` | `color_temperature_delta` | object (empty) |
| `GroupedLightGet` | `dimming_delta` | object (empty) |
| `GroupedLightGet` | `dynamics` | object (empty) |
| `HomekitGet` | `status_values` | array of status strings |
| `LightGet` | `color_temperature_delta` | object (empty) |
| `LightGet` | `dimming_delta` | object (empty) |
| `LightGet` | `effects_v2.action.effect_values` | array of effect names (the spec has `effect_values` only under `status`) |
| `LightGet` | `powerup.color` | `{mode, color_temperature: {mirek}}` |
| `LightGet` | `content_configuration` | `{orientation, order, association}` |
| `MatterGet` | `software_version_string` | string |
| `MotionAreaCandidateGet` | `capabilities` | array of strings |
| `MotionAreaCandidateGet` | `characteristics` | array |
| `SceneGet` | `actions[].action.effects_v2` | `{action: {effect, parameters}}` |
| `SceneGet` | `palette.effects_v2` | array of `{action: {effect, parameters}}` |
| `SceneGet` | `recall` | object (empty) |
| `SceneGet` | `status.last_recall` | date-time string |
| `SceneGet` | `last_actions_update` | `{source}` |
| `ZigbeeDeviceDiscoveryGet` | `action` | `{action_type_values: [...]}` |

Two more gaps matter for streaming, though no recorded fixture shows them yet, so `spec-defects.txt` cannot list them:

| Schema or path | Field | What the bridge sends |
|---|---|---|
| `EntertainmentConfigurationGet` | `active_streamer` | `ResourceIdentifier` (`rtype: auth_v1`) of the streaming app, present only while `active` (CLIP v2 reference) |
| `GET /auth/v1` | `hue-application-id` response header | the application id of the calling key, read by the hand-written `HueClient.applicationId()` |

## Types the bridge contradicts

These broke decoding outright, so the generator overrides them through `freeForm` in `codegen/naming-overrides.yaml` and they round-trip losslessly as `JsonObject`.

| Schema | Field | Spec | What the bridge sends |
|---|---|---|---|
| `BehaviorInstanceGet` | `dependees[]` | `ResourceIdentifier` | `{target: ResourceIdentifier, level, type}` |
| `Gradient` | `points[]` | `Color` (`{xy}`) | `{color: {xy}}` |
| `LightGradient` | `points[]` | `Color` (`{xy}`) | `{color: {xy}}` as in scenes; the recorded light showed no points, so this rests on the scene fixtures |

## Resource types the spec has no path for

`/clip/v2/resource` lists a `clip` resource (`{id, type, resources: [rtype...]}`). It decodes to `HueResource.Unknown` with its JSON intact. Its `resources` list also names `behavior_script_formula`, `power_output_configuration`, `private_group`, `private_scene` and `switch_input_configuration`, none of which the spec covers.

## Value ranges

| Schema | Field | Spec | What the bridge sends |
|---|---|---|---|
| `LightDynamics` | `speed` | maximum `0` | `0` to `1`: the bridge's PUT schema (`DynamicsFeaturePut`) has `maximum: 1`, accepts `0.8` and rejects `1.5` |
| `SupportedGradientMode` | values | 3 modes | a recorded gradient light also lists `segmented_palette` in `mode_values` |
