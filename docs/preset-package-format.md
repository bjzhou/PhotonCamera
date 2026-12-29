# Preset Package Format (`.pp`)

PhotonCamera exports and imports camera presets as self-contained `.pp` files. A `.pp` file is a standard ZIP archive containing a JSON manifest plus any custom LUT, DCP, or frame assets referenced by the preset.

## Importing and Exporting in the App

1. Open **Settings → Content Management → Presets**.
2. To import one or more `.pp` files, tap **⋮ → Import Preset** and select the `.pp` files.
3. To export a preset for backup or sharing, open the preset card menu (**⋮**) and tap **Export Preset**.

> Presets marked `professionalModeOnly: true` appear and activate only in Professional (RAW) mode. Presets with `professionalModeOnly: false` work in all photo modes—applying their general look everywhere and their RAW parameters when Professional mode is active.

## Archive Layout

```text
MyPreset.pp (ZIP archive)
├── manifest.json                   # Required package metadata and preset definition
├── resources/
│   ├── luts/
│   │   └── 0.plut                  # Optional bundled custom 3D LUT (v1–v4 .plut)
│   ├── dcps/
│   │   └── 0.dcp                   # Optional bundled custom DCP or XMP profile
│   └── frame/
│       ├── template.json           # Optional bundled custom frame template
│       └── assets/
│           └── 0-logo.png          # Optional frame image, logo, or font assets
```

### Archive Safety Limits

Enforced by `PresetPackageManager`:

- Maximum entries: `128`
- Maximum single entry size: `32 MiB`
- Maximum total uncompressed size: `128 MiB`
- Maximum `manifest.json` size: `1 MiB`
- Entry paths must use forward slashes (`/`), be at most 240 characters, and contain no leading `/`, `\`, `.`, or `..` segments.

## `manifest.json` Schema (v2)

```json
{
  "format": "com.hinnka.photon.preset",
  "version": 2,
  "preset": {
    "id": "custom_example_preset",
    "name": "Example Film",
    "isBuiltIn": false,
    "professionalModeOnly": false,
    "ultraHdrGainMapEnabled": false,
    "lutId": "custom_lut_example",
    "colorRecipe": {
      "exposure": -0.3,
      "contrast": 1.0,
      "saturation": 0.95,
      "highlights": -0.15,
      "shadows": 0.1,
      "temperature": 0.08,
      "tint": 0.04,
      "fade": 0.0,
      "lutIntensity": 0.9,
      "remarks": "Optional note shown in recipe remarks"
    },
    "effects": {
      "filmGrain": 0.18,
      "vignette": -0.15,
      "halation": 0.0,
      "bloom": 0.0
    },
    "rawMeteringMode": "SYSTEM_DEFAULT",
    "rawRenderingEngine": "Standard"
  },
  "resources": {
    "luts": [
      {
        "key": "custom_lut_example",
        "storage": "bundled",
        "entry": "resources/luts/0.plut",
        "name": {
          "en": "Example Film LUT",
          "zh": "示例胶片"
        },
        "category": "Film",
        "favorite": false
      }
    ],
    "dcps": []
  }
}
```

### Key Rules

- **`format`**: Must be `"com.hinnka.photon.preset"`.
- **`version`**: `1` or `2` (current exporter writes `2`).
- **`preset`**: Serialized `CameraPreset`. Unknown fields are ignored and omitted fields fall back to defaults. On import, PhotonCamera assigns a fresh `preset_<uuid>` ID and sets `isBuiltIn = false`.
- **`rawRenderingEngine`**: Supported values include `Standard`, `Hncs`, `Lumix`, `Canon`, `Leica`, `OppoMaster`, `AgX`, `Fotufilm`, `Spektrafilm`, `DarktableSigmoid`, and `DarktableFilmic`.
- **`resources.luts`**: Must list every LUT key referenced by `preset.lutId` (and `preset.rawBaselineLutId` if set):
  - `"storage": "reference"` — points to a built-in LUT ID (for example `leica_m9`, `nc`, `cc`, `ricoh_positive`).
  - `"storage": "bundled"` — embeds a `.plut` binary at `resources/luts/<index>.plut` with localized `name` map, `category`, and `favorite` flag.
- **`resources.dcps`**: Required in v2 (use `[]` if unused). Supports `"reference"` and `"bundled"` (`resources/dcps/<index>.dcp`; both `.dcp` and `.xmp` custom profiles are packaged under `.dcp` entries and detected by content on import).
- **`resources.frame`**: Omit when `preset.frameId` is `null` or omitted. When `preset.frameId` is set, provide either a built-in `"reference"` or `"bundled"` (`resources/frame/template.json`).

### Notable Parameter Conventions

- **Physical effects** (`filmGrain`, `vignette`, `halation`, `bloom`, `clarity`, `softLight`, `chromaticAberration`, `flash`, `noise`, `lowRes`) live in `preset.effects`.
- **`vignette`**: Negative values (`-1.0..0.0`) darken corners; positive values brighten corners.
- **`contrast`**: `0.5..1.5` (`1.0` = neutral; UI `-100..+100` maps linearly to `0.5..1.5`).
- **`saturation`**: `0.0..2.0` (`1.0` = neutral).
- **`exposure`**: `-2.0..+2.0` EV.
- **`lutIntensity`**: `0.0..2.0` (`1.0` = 100%).

## Bundled 3D LUT Binary Format (`.plut` v3)

Bundled LUTs use PhotonCamera's little-endian binary `.plut` format (`LutParser.kt`, `LutConverter.kt`):

| Offset | Type | Field | Notes |
| :--- | :--- | :--- | :--- |
| `0` | `char[4]` | Magic | ASCII `"PLUT"` (`0x54554C50` little-endian) |
| `4` | `uint32` | Version | `3` recommended (`1..4` accepted) |
| `8` | `uint32` | Dimension `N` | Cube grid size (`2..65`, typically `33`) |
| `12` | `uint32` | Data type | `0` = `UINT8`, `1` = `UINT16` (`0..65535`) |
| `16` | `uint32` | Transfer curve ID | `0` = `SRGB`, `1` = `LINEAR`, `2` = `VLOG`, `3` = `SLOG3`, `4` = `FLOG2`, `5` = `LOGC4` (legacy `9` also maps to `LOGC4`), `6` = `APPLE_LOG`, `7` = `HLG`, `8` = `ACES_CCT`, `10` = `LOG3G10`, `11` = `LLOG`, `12` = `CLOG3` |
| `20` | `uint32` | Color space ordinal | `0` = `SRGB`, `1` = `DCI_P3`, `2` = `BT2020`, `3` = `VGamut`, `4` = `ARRI4`, `5` = `AppleLog2`, `6` = `S_GAMUT3_CINE`, `7` = `ACES_AP1`, `8` = `ProPhoto`, `9` = `RED`, `10` = `FilmLightEGamut`, `11` = `HNCS`, `12` = `DisplayP3`, `13` = `CanonCinemaGamut` (see `ColorSpace.kt`) |
| `24` | `uint16[N³×3]` (or `uint8`) | RGB payload | Standard `.cube` order: Red fastest, Green middle, Blue slowest |
