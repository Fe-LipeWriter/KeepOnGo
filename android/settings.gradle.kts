// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement { repositories { google(); mavenCentral() } }
rootProject.name = "KeepOnGo"
include(":app")
