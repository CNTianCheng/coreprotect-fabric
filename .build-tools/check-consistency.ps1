$ErrorActionPreference = 'Stop'

# ---------------------------------------------------------------------------
# Repo consistency gates (three checks). This file is the single source of
# truth: CI runs it with pwsh, developers run it with Windows PowerShell 5.1.
#
#   A. mixins : the entries listed in coreprotect.mixins.json (mixins + client
#               + server) equal the mixin .java sources of the same tree, each
#               entry has a class of its own, and no listed entry repeats.
#   B. lang   : the five lang JSON files of every maintained tree carry exactly
#               the same key set as en_us.json, every value is a non-empty
#               string, the key count never drops below the floor, and all
#               three trees agree with each other.
#   C. version: CoreProtectFabric.MOD_VERSION == gradle.properties mod_version
#               == the version the root README lists for that tree.
#
# Exit code 0 = all three checks passed, 1 = at least one failed.
#
# Keep this file pure ASCII (AGENTS.md section 4): PowerShell reads a BOM-less
# script as ANSI on some Windows hosts, so a non-ASCII literal would silently
# turn into mojibake. Translated text belongs in the UTF-8 data files it reads.
# ---------------------------------------------------------------------------

$root = Split-Path -Parent $PSScriptRoot

# The maintained trees: every functional change lands in all three.
$trees = @(
    'coreprotect-fabric-1.21',
    'coreprotect-fabric-1.21.11',
    'coreprotect-fabric-26.1.2'
)

# Regression floor for the translation files (v1.9.4 has 139 keys per file).
$minLangKeys = 139
# How many individual bad keys to name per lang file before summarizing, so a
# mass regression does not print 139 lines per file.
$langValueReportLimit = 10
$expectedLangFiles = @('en_us.json', 'ja_jp.json', 'ru_ru.json', 'zh_cn.json', 'zh_tw.json')

$failures = @()
$failed = @{}

function Add-CheckFailure {
    param([string]$Check, [string]$Message)
    $script:failed[$Check] = $true
    $script:failures += ('[{0}] {1}' -f $Check, $Message)
}

function Read-Utf8Text {
    param([string]$Path)
    return [System.IO.File]::ReadAllText($Path, [System.Text.Encoding]::UTF8)
}

function Format-RelPath {
    param([string]$FullPath)
    if ($FullPath.StartsWith($root, [System.StringComparison]::OrdinalIgnoreCase)) {
        $relative = $FullPath.Substring($root.Length)
        return ($relative -replace '^[\\/]+', '')
    }
    return $FullPath
}

function New-OrdinalSet {
    param([string[]]$Keys)
    $set = [System.Collections.Generic.HashSet[string]]::new([System.StringComparer]::Ordinal)
    foreach ($key in $Keys) {
        [void]$set.Add($key)
    }
    return $set
}

function Get-ReadmeVersionForTree {
    param([string[]]$Lines, [string]$Tree)
    # The README version matrix row for a tree looks like
    #   | **1.21** | **1.9.4** | [`coreprotect-fabric-1.21/`](./coreprotect-fabric-1.21) | 21 |
    # so the version is the cell directly before the cell that links the tree.
    $needle = '`' + $Tree + '/`'
    for ($index = 0; $index -lt $Lines.Count; $index++) {
        $line = $Lines[$index]
        if ($line.IndexOf($needle, [System.StringComparison]::Ordinal) -lt 0) { continue }
        $cells = $line -split '\|'
        for ($cell = 1; $cell -lt $cells.Count; $cell++) {
            if ($cells[$cell].IndexOf($needle, [System.StringComparison]::Ordinal) -lt 0) { continue }
            $versionMatch = [regex]::Match($cells[$cell - 1], '[0-9]+\.[0-9]+\.[0-9]+')
            if ($versionMatch.Success) {
                return [pscustomobject]@{ Version = $versionMatch.Value; Line = ($index + 1) }
            }
        }
    }
    return $null
}

Write-Output ('Repo root: {0}' -f $root)
Write-Output ('Trees    : {0}' -f ($trees -join ', '))
Write-Output ''

# ---------------------------------------------------------------------------
# Check A - mixin entries and mixin sources stay in sync
# ---------------------------------------------------------------------------
$checkMixin = 'A mixins'
Write-Output ('== {0}: coreprotect.mixins.json entries == mixin sources ==' -f $checkMixin)

foreach ($tree in $trees) {
    $before = $failures.Count
    $treeRoot = Join-Path $root $tree
    if (-not (Test-Path -LiteralPath $treeRoot)) {
        Add-CheckFailure $checkMixin ('{0}: tree directory is missing' -f $tree)
        continue
    }

    $configPath = Join-Path $treeRoot 'src/main/resources/coreprotect.mixins.json'
    if (-not (Test-Path -LiteralPath $configPath)) {
        Add-CheckFailure $checkMixin ('{0}: src/main/resources/coreprotect.mixins.json is missing' -f $tree)
        continue
    }

    $config = $null
    try {
        $config = Read-Utf8Text $configPath | ConvertFrom-Json
    } catch {
        Add-CheckFailure $checkMixin ('{0}: coreprotect.mixins.json is not valid JSON ({1})' -f $tree, $_.Exception.Message)
        continue
    }
    if ($null -eq $config) {
        Add-CheckFailure $checkMixin ('{0}: coreprotect.mixins.json parsed to nothing' -f $tree)
        continue
    }

    $packageName = [string]$config.package
    if ([string]::IsNullOrWhiteSpace($packageName)) {
        Add-CheckFailure $checkMixin ('{0}: coreprotect.mixins.json has no "package" field' -f $tree)
        continue
    }

    $mixinDir = Join-Path $treeRoot ('src/main/java/' + ($packageName -replace '\.', '/'))
    if (-not (Test-Path -LiteralPath $mixinDir)) {
        Add-CheckFailure $checkMixin ('{0}: mixin package "{1}" has no source directory ({2})' -f $tree, $packageName, (Format-RelPath $mixinDir))
        continue
    }

    # Every section that may hold entries; a missing section counts as empty.
    $sections = @('mixins', 'client', 'server')
    $sectionCount = @{}
    $entries = @()
    foreach ($section in $sections) {
        $property = $config.PSObject.Properties[$section]
        $items = @()
        if ($null -ne $property -and $null -ne $property.Value) {
            $items = @($property.Value)
        }
        $sectionCount[$section] = $items.Count
        foreach ($item in $items) {
            if ($null -eq $item) { continue }
            $entries += [pscustomobject]@{ Section = $section; Name = ([string]$item).Trim() }
        }
    }

    # Source classes keyed by their name relative to the mixin package.
    $sources = @{}
    $javaFiles = @(Get-ChildItem -LiteralPath $mixinDir -Recurse -Filter '*.java' -File -ErrorAction SilentlyContinue)
    foreach ($file in $javaFiles) {
        $relative = $file.FullName.Substring($mixinDir.Length)
        $relative = $relative -replace '^[\\/]+', ''
        $className = (($relative -replace '[\\/]', '.') -replace '\.java$', '')
        $sources[$className] = $file.FullName
    }

    $listed = @{}
    foreach ($entry in $entries) {
        if ([string]::IsNullOrWhiteSpace($entry.Name)) {
            Add-CheckFailure $checkMixin ('{0}: empty entry in section "{1}"' -f $tree, $entry.Section)
            continue
        }
        if ($listed.ContainsKey($entry.Name)) {
            Add-CheckFailure $checkMixin ('{0}: "{1}" is listed more than once (section "{2}")' -f $tree, $entry.Name, $entry.Section)
            continue
        }
        $listed[$entry.Name] = $true
        if (-not $sources.ContainsKey($entry.Name)) {
            Add-CheckFailure $checkMixin ('{0}: entry "{1}" (section "{2}") has no source file under {3}' -f $tree, $entry.Name, $entry.Section, (Format-RelPath $mixinDir))
        }
    }

    $unlisted = @()
    foreach ($className in $sources.Keys) {
        if (-not $listed.ContainsKey($className)) { $unlisted += $className }
    }
    if ($unlisted.Count -gt 0) {
        Add-CheckFailure $checkMixin ('{0}: {1} mixin source file(s) not listed in coreprotect.mixins.json: {2}' -f $tree, $unlisted.Count, ((@($unlisted) | Sort-Object) -join ', '))
    }

    if ($entries.Count -ne $sources.Count) {
        Add-CheckFailure $checkMixin ('{0}: {1} json entries (mixins {2} + client {3} + server {4}) but {5} mixin sources under {6}' -f $tree, $entries.Count, $sectionCount['mixins'], $sectionCount['client'], $sectionCount['server'], $sources.Count, (Format-RelPath $mixinDir))
    }

    if ($failures.Count -eq $before) {
        Write-Output ('  PASS {0}: {1} entries (mixins {2} + client {3} + server {4}) = {5} sources, every entry has a class' -f $tree, $entries.Count, $sectionCount['mixins'], $sectionCount['client'], $sectionCount['server'], $sources.Count)
    } else {
        Write-Output ('  FAIL {0}: see details below' -f $tree)
    }
}

# ---------------------------------------------------------------------------
# Check B - the five lang files of every tree share one key set and no blank value
# ---------------------------------------------------------------------------
$checkLang = 'B lang keys'
Write-Output ''
Write-Output ('== {0}: lang key sets match en_us.json, no empty values (floor {1} keys) ==' -f $checkLang, $minLangKeys)

$keysByTree = @{}
$langDirByTree = @{}
foreach ($tree in $trees) {
    $before = $failures.Count
    $treeRoot = Join-Path $root $tree
    if (-not (Test-Path -LiteralPath $treeRoot)) {
        Add-CheckFailure $checkLang ('{0}: tree directory is missing' -f $tree)
        continue
    }

    $assetsDir = Join-Path $treeRoot 'src/main/resources/assets'
    if (-not (Test-Path -LiteralPath $assetsDir)) {
        Add-CheckFailure $checkLang ('{0}: src/main/resources/assets is missing' -f $tree)
        continue
    }

    $langDir = $null
    foreach ($namespace in @(Get-ChildItem -LiteralPath $assetsDir -Directory)) {
        $candidate = Join-Path $namespace.FullName 'lang'
        if (-not (Test-Path -LiteralPath $candidate)) { continue }
        if ($null -ne $langDir) {
            Add-CheckFailure $checkLang ('{0}: more than one assets/<namespace>/lang directory ({1})' -f $tree, (Format-RelPath $candidate))
            continue
        }
        $langDir = $candidate
    }
    if ($null -eq $langDir) {
        Add-CheckFailure $checkLang ('{0}: no assets/<namespace>/lang directory under src/main/resources/assets' -f $tree)
        continue
    }
    $langDirByTree[$tree] = Format-RelPath $langDir

    $files = @(Get-ChildItem -LiteralPath $langDir -Filter '*.json' -File)
    $fileNames = @($files | ForEach-Object { $_.Name })

    $missingFiles = @($expectedLangFiles | Where-Object { $fileNames -notcontains $_ })
    $unexpectedFiles = @($fileNames | Where-Object { $expectedLangFiles -notcontains $_ } | Sort-Object)
    if ($missingFiles.Count -gt 0) {
        Add-CheckFailure $checkLang ('{0}: missing lang file(s): {1}' -f $tree, ($missingFiles -join ', '))
    }
    if ($unexpectedFiles.Count -gt 0) {
        Add-CheckFailure $checkLang ('{0}: unexpected lang file(s) the gate does not cover: {1}' -f $tree, ($unexpectedFiles -join ', '))
    }

    $keysByFile = @{}
    $enKeys = $null
    foreach ($file in $files) {
        $document = $null
        try {
            $document = Read-Utf8Text $file.FullName | ConvertFrom-Json
        } catch {
            Add-CheckFailure $checkLang ('{0}: {1} is not valid JSON ({2})' -f $tree, $file.Name, $_.Exception.Message)
            continue
        }
        if ($null -eq $document) {
            Add-CheckFailure $checkLang ('{0}: {1} parsed to nothing' -f $tree, $file.Name)
            continue
        }
        $keys = @($document.PSObject.Properties | ForEach-Object { $_.Name })
        if ($keys.Count -eq 0) {
            Add-CheckFailure $checkLang ('{0}: {1} has no keys' -f $tree, $file.Name)
            continue
        }
        $keysByFile[$file.Name] = $keys

        # A key that exists but carries an empty value is a missing translation
        # too, so every value has to be a non-empty string. The check runs on
        # all five files of every tree, en_us.json included. Values are compared
        # after Trim(): whitespace-only counts as empty. (When this gate was
        # written all 15 files had 2085 non-empty values, so no legitimate
        # blank entry exists to protect.)
        $valueIssues = @()
        foreach ($property in $document.PSObject.Properties) {
            if ($property.Value -isnot [string]) {
                $valueIssues += ('{0}:{1}:{2} value is not a string (lang values must be strings)' -f $tree, $file.Name, $property.Name)
                continue
            }
            if (([string]$property.Value).Trim().Length -eq 0) {
                $valueIssues += ('{0}:{1}:{2} has an empty translation value' -f $tree, $file.Name, $property.Name)
            }
        }
        $reported = 0
        foreach ($issue in $valueIssues) {
            if ($reported -ge $langValueReportLimit) { break }
            Add-CheckFailure $checkLang $issue
            $reported++
        }
        if ($valueIssues.Count -gt $reported) {
            Add-CheckFailure $checkLang ('{0}:{1}: {2} more key(s) have an empty or non-string translation value' -f $tree, $file.Name, ($valueIssues.Count - $reported))
        }

        if ($file.Name -eq 'en_us.json') { $enKeys = $keys }
    }

    if ($null -eq $enKeys) {
        Add-CheckFailure $checkLang ('{0}: en_us.json is missing or unreadable, so the baseline is unknown' -f $tree)
        continue
    }
    if ($enKeys.Count -lt $minLangKeys) {
        Add-CheckFailure $checkLang ('{0}: en_us.json has {1} keys, below the {2} key floor' -f $tree, $enKeys.Count, $minLangKeys)
    }

    $enSet = New-OrdinalSet $enKeys
    foreach ($name in @($keysByFile.Keys | Sort-Object)) {
        if ($name -eq 'en_us.json') { continue }
        $keys = $keysByFile[$name]
        if ($keys.Count -lt $minLangKeys) {
            Add-CheckFailure $checkLang ('{0}: {1} has {2} keys, below the {3} key floor' -f $tree, $name, $keys.Count, $minLangKeys)
        }
        $keySet = New-OrdinalSet $keys
        $missingKeys = @($enKeys | Where-Object { -not $keySet.Contains($_) } | Sort-Object)
        $extraKeys = @($keys | Where-Object { -not $enSet.Contains($_) } | Sort-Object)
        if ($missingKeys.Count -gt 0) {
            Add-CheckFailure $checkLang ('{0}: {1} misses {2} key(s) present in en_us.json: {3}' -f $tree, $name, $missingKeys.Count, ($missingKeys -join ', '))
        }
        if ($extraKeys.Count -gt 0) {
            Add-CheckFailure $checkLang ('{0}: {1} has {2} key(s) absent from en_us.json: {3}' -f $tree, $name, $extraKeys.Count, ($extraKeys -join ', '))
        }
    }

    $keysByTree[$tree] = $keysByFile
    if ($failures.Count -eq $before) {
        Write-Output ('  PASS {0}: {1} files, {2} keys in en_us.json, every file matches the key set, every value is non-empty' -f $tree, $keysByFile.Count, $enKeys.Count)
    } else {
        Write-Output ('  FAIL {0}: see details below' -f $tree)
    }
}

# Cross-tree comparison: the three maintained trees are edited together, so a
# key set that only drifts in one tree is a bug even when en_us matches there.
$baselineTree = $trees[0]
if ($keysByTree.ContainsKey($baselineTree)) {
    $baselineKeys = $keysByTree[$baselineTree]
    foreach ($tree in $trees) {
        if ($tree -eq $baselineTree) { continue }
        if (-not $keysByTree.ContainsKey($tree)) { continue }
        $treeKeys = $keysByTree[$tree]
        $before = $failures.Count
        foreach ($name in $expectedLangFiles) {
            if (-not $baselineKeys.ContainsKey($name)) { continue }
            if (-not $treeKeys.ContainsKey($name)) { continue }
            $referenceSet = New-OrdinalSet $baselineKeys[$name]
            $treeSet = New-OrdinalSet $treeKeys[$name]
            $missingKeys = @($baselineKeys[$name] | Where-Object { -not $treeSet.Contains($_) } | Sort-Object)
            $extraKeys = @($treeKeys[$name] | Where-Object { -not $referenceSet.Contains($_) } | Sort-Object)
            if ($missingKeys.Count -gt 0) {
                Add-CheckFailure $checkLang ('{0}: {1} misses {2} key(s) that {3} has: {4}' -f $tree, $name, $missingKeys.Count, $baselineTree, ($missingKeys -join ', '))
            }
            if ($extraKeys.Count -gt 0) {
                Add-CheckFailure $checkLang ('{0}: {1} has {2} key(s) that {3} does not: {4}' -f $tree, $name, $extraKeys.Count, $baselineTree, ($extraKeys -join ', '))
            }
        }
        if ($failures.Count -eq $before) {
            Write-Output ('  PASS {0}: key sets identical to {1} for all {2} lang files' -f $tree, $baselineTree, $expectedLangFiles.Count)
        }
    }
}

# ---------------------------------------------------------------------------
# Check C - one version number in three places per tree
# ---------------------------------------------------------------------------
$checkVersion = 'C version'
Write-Output ''
Write-Output ('== {0}: MOD_VERSION == gradle.properties mod_version == README version ==' -f $checkVersion)

$readmeLines = @()
$readmePath = Join-Path $root 'README.md'
if (Test-Path -LiteralPath $readmePath) {
    $readmeLines = @((Read-Utf8Text $readmePath) -split "\r?\n")
} else {
    Add-CheckFailure $checkVersion 'README.md is missing at the repo root'
}

$versions = @{}
foreach ($tree in $trees) {
    $before = $failures.Count
    $treeRoot = Join-Path $root $tree

    $javaVersion = $null
    $javaPath = Join-Path $treeRoot 'src/main/java/net/coreprotect/fabric/CoreProtectFabric.java'
    if (-not (Test-Path -LiteralPath $javaPath)) {
        Add-CheckFailure $checkVersion ('{0}: src/main/java/net/coreprotect/fabric/CoreProtectFabric.java is missing' -f $tree)
    } else {
        $javaText = Read-Utf8Text $javaPath
        $javaMatches = [regex]::Matches($javaText, 'MOD_VERSION\s*=\s*"([^"]+)"')
        if ($javaMatches.Count -eq 1) {
            $javaVersion = $javaMatches[0].Groups[1].Value
        } elseif ($javaMatches.Count -eq 0) {
            Add-CheckFailure $checkVersion ('{0}: CoreProtectFabric.java has no MOD_VERSION literal' -f $tree)
        } else {
            Add-CheckFailure $checkVersion ('{0}: CoreProtectFabric.java declares MOD_VERSION {1} times' -f $tree, $javaMatches.Count)
        }
    }

    $gradleVersion = $null
    $gradlePath = Join-Path $treeRoot 'gradle.properties'
    if (-not (Test-Path -LiteralPath $gradlePath)) {
        Add-CheckFailure $checkVersion ('{0}: gradle.properties is missing' -f $tree)
    } else {
        $gradleText = Read-Utf8Text $gradlePath
        $gradleMatches = [regex]::Matches($gradleText, '(?m)^\s*mod_version\s*=\s*(\S+)\s*$')
        if ($gradleMatches.Count -eq 1) {
            $gradleVersion = $gradleMatches[0].Groups[1].Value
        } elseif ($gradleMatches.Count -eq 0) {
            Add-CheckFailure $checkVersion ('{0}: gradle.properties has no mod_version entry' -f $tree)
        } else {
            Add-CheckFailure $checkVersion ('{0}: gradle.properties declares mod_version {1} times' -f $tree, $gradleMatches.Count)
        }
    }

    $readmeVersion = $null
    $readmeLine = 0
    if ($readmeLines.Count -gt 0) {
        $anchor = Get-ReadmeVersionForTree -Lines $readmeLines -Tree $tree
        if ($null -eq $anchor) {
            Add-CheckFailure $checkVersion ('{0}: README.md has no version matrix row linking `{0}/` with a version' -f $tree)
        } else {
            $readmeVersion = $anchor.Version
            $readmeLine = $anchor.Line
        }
    }

    if ($null -eq $javaVersion -or $null -eq $gradleVersion -or $null -eq $readmeVersion) {
        Write-Output ('  FAIL {0}: a version anchor is unreadable, see details below' -f $tree)
        continue
    }

    if ($javaVersion -ne $gradleVersion) {
        Add-CheckFailure $checkVersion ('{0}: CoreProtectFabric.MOD_VERSION is "{1}" but gradle.properties mod_version is "{2}"' -f $tree, $javaVersion, $gradleVersion)
    }
    if ($javaVersion -ne $readmeVersion) {
        Add-CheckFailure $checkVersion ('{0}: version is "{1}" but README.md:{2} lists "{3}"' -f $tree, $javaVersion, $readmeLine, $readmeVersion)
    }

    $versions[$tree] = $javaVersion
    if ($failures.Count -eq $before) {
        Write-Output ('  PASS {0}: MOD_VERSION "{1}" = mod_version "{2}" = README.md:{3} "{4}"' -f $tree, $javaVersion, $gradleVersion, $readmeLine, $readmeVersion)
    } else {
        Write-Output ('  FAIL {0}: see details below' -f $tree)
    }
}

# All three trees must ship the same version; drifting them is a release trap.
if ($versions.Count -eq $trees.Count) {
    $distinct = @($versions.Values | Sort-Object -Unique)
    if ($distinct.Count -gt 1) {
        $pairs = @()
        foreach ($tree in $trees) { $pairs += ('{0}="{1}"' -f $tree, $versions[$tree]) }
        Add-CheckFailure $checkVersion ('the maintained trees disagree on the version: {0}' -f ($pairs -join ', '))
    } else {
        Write-Output ('  PASS all {0} trees share version "{1}"' -f $trees.Count, $distinct[0])
    }
}

# A version in the README title, when present, has to agree as well.
if ($readmeLines.Count -gt 0) {
    $titleLine = $null
    foreach ($line in $readmeLines) {
        if ($line -match '^#\s') { $titleLine = $line; break }
    }
    if ($null -ne $titleLine) {
        $titleMatch = [regex]::Match($titleLine, 'v?([0-9]+\.[0-9]+\.[0-9]+)')
        if ($titleMatch.Success) {
            $titleVersion = $titleMatch.Groups[1].Value
            if ($versions.Count -gt 0) {
                $mismatched = @()
                foreach ($tree in $versions.Keys) {
                    if ($versions[$tree] -ne $titleVersion) { $mismatched += ('{0}="{1}"' -f $tree, $versions[$tree]) }
                }
                if ($mismatched.Count -gt 0) {
                    Add-CheckFailure $checkVersion ('README.md title says "{0}" but these trees disagree: {1}' -f $titleVersion, ($mismatched -join ', '))
                } else {
                    Write-Output ('  PASS README.md title also carries "{0}"' -f $titleVersion)
                }
            }
        } else {
            Write-Output '  NOTE README.md title carries no version; the per-tree README anchor is the version matrix row'
        }
    }
}

# ---------------------------------------------------------------------------
# Summary
# ---------------------------------------------------------------------------
$checkNames = @($checkMixin, $checkLang, $checkVersion)
$failedChecks = @()
foreach ($name in $checkNames) {
    if ($failed.ContainsKey($name)) { $failedChecks += $name }
}

Write-Output ''
Write-Output '== summary =='
foreach ($name in $checkNames) {
    $state = 'PASS'
    if ($failed.ContainsKey($name)) { $state = 'FAIL' }
    Write-Output ('  {0}: {1}' -f $name, $state)
}

if ($failedChecks.Count -eq 0) {
    Write-Output ('Consistency OK: {0}/{1} checks passed.' -f $checkNames.Count, $checkNames.Count)
    exit 0
}

Write-Output ('Consistency FAILED: {0}/{1} checks failed.' -f $failedChecks.Count, $checkNames.Count)
Write-Output 'Details:'
foreach ($failure in $failures) {
    Write-Output ('  - {0}' -f $failure)
}
exit 1
