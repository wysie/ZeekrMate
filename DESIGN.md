---
name: ZeekrMate Android
description: Porcelain and graphite controls for a Zeekr owner.
colors:
  primary-light: "#325E82"
  on-primary-light: "#FFFFFF"
  primary-dark: "#A1C6E7"
  on-primary-dark: "#132434"
  secured-light: "#286D51"
  secured-dark: "#83CFAB"
  energy-light: "#885605"
  energy-dark: "#F1C36F"
  critical-light: "#AA3038"
  critical-dark: "#FF9191"
  charge-glow: "#31E08A"
  background-light: "#F8F8F7"
  background-dark: "#121417"
  surface-light: "#FCFDFD"
  surface-dark: "#1C1F22"
  surface-raised-light: "#E9EDF0"
  surface-raised-dark: "#25292D"
  surface-strong-light: "#DDE4E9"
  surface-strong-dark: "#30363C"
  line-light: "#D6DDE2"
  line-dark: "#363B40"
  text-light: "#171D23"
  text-dark: "#F0F2F4"
  muted-light: "#50606D"
  muted-dark: "#ADB5BD"
  faint-light: "#637481"
  faint-dark: "#8B959F"
typography:
  battery:
    fontFamily: Inter
    fontSize: "23px"
    fontWeight: 600
  range:
    fontFamily: Inter
    fontSize: "20px"
    fontWeight: 500
  page-title:
    fontFamily: Inter
    fontSize: "28px"
    fontWeight: 700
  sheet-title:
    fontFamily: Inter
    fontSize: "22px"
    fontWeight: 700
  card-title:
    fontFamily: Inter
    fontSize: "16px"
    fontWeight: 600
  row-title:
    fontFamily: Inter
    fontSize: "15px"
    fontWeight: 600
  row-supporting:
    fontFamily: Inter
    fontSize: "12.5px"
    fontWeight: 400
  tab-label:
    fontFamily: Inter
    fontSize: "11.5px"
    fontWeight: 500
  tab-label-selected:
    fontFamily: Inter
    fontSize: "11.5px"
    fontWeight: 600
rounded:
  extra-small: "6px"
  small: "10px"
  medium: "12px"
  large: "16px"
  extra-large: "22px"
  control: "10px"
  field: "10px"
spacing:
  inset-small: "4px"
  gap-small: "8px"
  gap-medium: "12px"
  section-gap: "16px"
  page-gutter: "20px"
  page-bottom: "24px"
components:
  button-primary-light:
    backgroundColor: "{colors.primary-light}"
    textColor: "{colors.on-primary-light}"
    typography: "{typography.row-title}"
    rounded: "{rounded.control}"
    padding: "10px 14px"
  button-primary-dark:
    backgroundColor: "{colors.primary-dark}"
    textColor: "{colors.on-primary-dark}"
    typography: "{typography.row-title}"
    rounded: "{rounded.control}"
    padding: "10px 14px"
  card-light:
    backgroundColor: "{colors.surface-light}"
    textColor: "{colors.text-light}"
    rounded: "{rounded.large}"
    padding: "{spacing.section-gap}"
  card-dark:
    backgroundColor: "{colors.surface-dark}"
    textColor: "{colors.text-dark}"
    rounded: "{rounded.large}"
    padding: "{spacing.section-gap}"
  text-field-light:
    backgroundColor: "{colors.surface-raised-light}"
    textColor: "{colors.text-light}"
    rounded: "{rounded.field}"
  text-field-dark:
    backgroundColor: "{colors.surface-raised-dark}"
    textColor: "{colors.text-dark}"
    rounded: "{rounded.field}"
---

# ZeekrMate Android Design System

## Overview

ZeekrMate is a native Android companion for the owner’s Zeekr. Porcelain Light and graphite Dark use the same compact Compose layout. The Vehicle tab leads with reported battery and estimated range, with the existing car render immediately below.

The redesign is implemented in the Studio theme. Auto follows the device appearance, Light and Dark set it explicitly, and Classic is a separate appearance option. This design reference covers the private ZeekrMate Android app. The home-screen widget has a separate design scope.

## Colors

### Primary

Muted blue identifies primary actions, focused fields and selected choices. The porcelain palette uses deeper blue, while the graphite palette uses a lighter blue with dark text on a filled button.

### Secondary

Green marks secured or confirmed states where emphasis helps. The brighter charge green belongs to charging visuals, including the render’s charging outline and the active charge bar.

### Tertiary

Amber marks energy, heating, charging and states that warrant attention. Red marks errors and destructive actions. Pair status color with readable text, an icon or a change in shape so the state is identifiable without color.

### Neutral

The page ground carries the main reading order. The first surface groups related content. Raised surfaces distinguish fields, secondary actions and choice controls. The accent marks the selected tab. Primary, muted and faint text provide a clear hierarchy. A hairline divides related rows.

## Typography

Inter is packaged as a variable font with regular, medium, semibold and bold weights. Compose’s Material type roles retain relative line heights. In the frontmatter, `px` records the nominal preview size at scale 1. Use `sp` for type and tracking and `dp` for spacing and shape in Android.

- The Vehicle summary pairs a 23 sp semibold battery percentage with a 20 sp medium range. The battery glyph also shows the reported level.
- Page headings use Material Headline Medium at 28 sp. Sheet titles are 22 sp bold and section headings use Material Title Medium at 16 sp.
- Control rows use 15 sp semibold titles and Material Body Medium for supporting text. Native Material destinations carry both an icon and a text label.

## Layout

Studio pages use a scrolling column with 20 dp side gutters, 12 dp top padding, 24 dp bottom padding and 16 dp between sections. Vehicle keeps the same side gutters and uses a tighter 10 dp rhythm. Its quick controls sit two across with a divider between rows.

Let supporting text wrap and let rows grow with it. Location stacks its primary actions on narrower or larger-text layouts. The app respects system and display-cutout insets and constrains reading width on larger windows.

## Elevation & Depth

**The Tonal Depth Rule.** Use tonal steps to separate panels from the page. Keep simple groups of rows on the page ground and use a 1 dp rule when they need separation.

The vehicle render retains its soft light pool in Dark to keep dark paint and roof edges visible.

## Shapes

Shared panels use 16 dp corners, controls use 10 dp corners, and status pills use capsule corners. The selected navigation destination uses accent colour and a bold label. Vehicle appearance lives in Settings.

## Components

### Actions and fields

- Shared action buttons have a 50 dp minimum height. The primary action uses the blue fill, tonal buttons use a raised surface and outline buttons use a hairline. Destructive actions use a red tint and border. A busy action adds a spinner and prevents a second tap.
- Shared action rows have a 48 dp minimum height. Give icon-only actions a readable accessibility label. A switch row exposes one switch action across the whole row.
- Text fields use a raised fill and show a blue outline on focus or a red outline on error. Segmented choices use a tinted fill and outline for the selected option. Status pills pair a quiet tint with a short state label.

### Navigation

Vehicle, Location, Security, Schedule and Settings use the Material bottom navigation bar on compact windows and a navigation rail from 700 dp. The parent destination remains selected when a child screen opens.

### Vehicle

Place battery and range together above the car. Follow them with motion state and report age. Expanding the summary reveals the exact timestamp and charge-limit control. The 009 opens at a raised front three-quarter angle. Drag across it to orbit and vertically to change elevation. It settles back to its live pose after release. Other cars use the camera angles available for their render pack.

Place the slide-to-lock control after the car when lock state is known. Group Climate, Charging, Windows and Trunk in one list with their states aligned to the trailing edge. Show Fridge and other equipment actions when the vehicle supports them.

### Location, Security, Schedule and Settings

- Location puts the reported position, timestamp and actions above the map. The map shrinks to a short availability message during loading or failure. Directions opens a maps app. Find car offers Flash lights and Honk and flash.
- Security leads with reported lock state. Digital Key sits under Access. Sentry, auto-arm and supported PIN-controlled features sit under Protection.
- Schedule keeps departure editing and enabling as separate actions and confirms deletion by schedule name. The charging overview shows the window, timeline and current setting. Edit charging schedule reveals the time and switch controls. The timeline handles overnight periods.
- Settings follows the spacing and section titles in Security. Account leads with the sign-in status. The active vehicle, Preferences and Support each group related controls on the same surfaces as Vehicle. Use filled icons, muted values and at least 48 dp per row. Longer values wrap below the label and the page scrolls naturally.
- Appearance, Units and Quick actions & widget open bottom sheets. Slide to unlock stays on the main page. Account, Paint & grille (Paint colour on other models), Logs and diagnostics, App updates and About ZeekrMate open dedicated pages. Both themes use this navigation.

### Home-screen widget

Use the porcelain or graphite ground with a compact status header and flat shortcut rows. Center the short card within taller launcher slots and keep the dashboard usable when the launcher lets it resize to one row. An explicitly expanded narrow widget can show a second row of controls. Thin rules separate the icon-only controls. Shape, fill and color carry the reported state. Battery and range lead. A location line shows the last reported address or coordinates where the widget has room. The car image follows the model, paint and grille where artwork is available. Show the report time when space permits. Command feedback expires independently of the address. On short widgets, use the caption area for feedback so the location stays readable.

Use the closed padlock for a reported locked car and an open padlock for a reported unlocked car. The trunk has one raised-hatch symbol with an amber marker when the car reports it open. Label each action separately for accessibility. Keep the previous reported state until the car confirms a change. A compact cell keeps the main metric and lock shortcut. Wider or taller cells can show climate, trunk, charge port, Sentry and vehicle locator.

## Do's and Don'ts

- **The Reported State Rule.** Use vehicle data and command read-back for displayed state. Give unknown and pending states their own readable treatment.
- Use equipment availability to decide which actions appear. Tie vehicle lighting effects to the state that triggers them.
