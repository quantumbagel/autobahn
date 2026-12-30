<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Autobahn documentation

Start with the [build and setup guide](../README.md) to run Autobahn. For code, the [module index](../README.md#modules)
links to each module's README. This directory covers work that spans modules.

## Understand or change a feature

- [Architecture](ARCHITECTURE.md): dependencies, ownership, the edit path and how the car session works.
- [Design](DESIGN.md): how the interface looks and speaks to the user.
- [Extending Autobahn](EXTENDING.md): where to add a feature and connect it to the existing registries.
- [Privacy and security](PRIVACY_AND_SECURITY.md): permissions, stored data, network access and the App windows trust model.
- [Compatibility](COMPATIBILITY.md): Android window-hosting constraints and app-specific behavior.
- [Assistant efficiency](ASSISTANT_EFFICIENCY.md): how to interpret assistant request counts.

## Verify or release a build

- [Device checks](DEVICE_CHECKS.md) begins with an hour with a tablet and an hour with a car. [TESTED.md](TESTED.md) records what actually ran and where, and [STATUS.md](../STATUS.md) sums it up.
- [evidence/](evidence/README.md) holds the individual run notes and raw observations behind those summaries.
- [Release](RELEASE.md) covers preparing, checking and signing a release.

The two SVGs are the [Autobahn mark](autobahn.svg) and the [wordmark](autobahn-wordmark.svg) used in the root README.

Keep decisions in [DECISIONS.md](../DECISIONS.md), outstanding work in [STATUS.md](../STATUS.md) and user-visible
changes in [CHANGELOG.md](../CHANGELOG.md). After editing Markdown, run `python3 tools/check-docs.py` from the root.
