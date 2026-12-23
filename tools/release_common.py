"""Public release metadata and APK payload verification. No credentials or network access."""
import hashlib
import json
from pathlib import Path
import re
import zipfile

PACKAGE = "com.zsz.studyassistant"
COMPAT_BRANCH = "Compatible"
VERSION = re.compile(r"[0-9]+(?:\.[0-9]+){2,3}(?:_beta(?:[1-9][0-9]*)?)?(?:_Compat)?")
SIGNATURE_ENTRY = re.compile(r"META-INF/(?:MANIFEST\.MF|[^/]+\.(?:SF|RSA|DSA|EC))", re.IGNORECASE)
MAPPING_ARTIFACT = "mapping.txt.cms"

def android_build_tools(sdk, root=None):
    """Use the same explicit SDK tools as Gradle, never the newest installed directory."""
    root = Path(root) if root is not None else Path(__file__).resolve().parents[1]
    catalog = (root / "gradle/libs.versions.toml").read_text(encoding="utf-8")
    match = re.search(r'^androidBuildTools\s*=\s*"([0-9]+\.[0-9]+\.[0-9]+)"\s*$', catalog, re.M)
    if not match:
        raise ValueError("Missing stable androidBuildTools version in version catalog")
    if not sdk:
        raise ValueError("Android SDK directory is not configured")
    return Path(sdk) / "build-tools" / match.group(1)

def numeric_version(version):
    if not VERSION.fullmatch(version):
        raise ValueError("Invalid release version")
    return version.removesuffix("_Compat").partition("_beta")[0]

def release_tag(version, distribution="main"):
    numeric_version(version)
    if distribution not in ("main", "compat"):
        raise ValueError("Unknown release distribution")
    if version.endswith("_Compat") and distribution != "compat":
        raise ValueError("Compat suffix requires compatibility distribution")
    # Old clients normalize tags at the first underscore: compat becomes version 0.
    return ("compat_v" if distribution == "compat" else "v") + version

def release_tags(version, distribution):
    historical = release_tag(version, distribution)
    if distribution == "compat" and version.endswith("_Compat"):
        return (historical, "v" + version)
    return (historical,)

def version_from_tag(tag):
    version = tag.removeprefix("compat_").removeprefix("v")
    numeric_version(version)
    return version

def distribution_identity(value):
    distribution = value.get("distribution", "main")
    if distribution not in ("main", "compat"):
        raise ValueError("Unknown release distribution")
    if distribution == "compat":
        if value.get("minSdk") != 28 or value.get("maxSdk") != 35:
            raise ValueError("Compatibility distribution requires API 28 through 35")
        return dict(distribution="compat", maxSdk=35)
    if "maxSdk" in value:
        raise ValueError("Main distribution must not acquire a compatibility ceiling")
    return {}

def apk_distribution(path):
    """Bind distribution to candidate payload, while preserving historical APKs."""
    with zipfile.ZipFile(path) as archive:
        if "assets/distribution.json" not in archive.namelist():
            return {}
        value = json.loads(archive.read("assets/distribution.json"))
    return distribution_identity(value)

def release_branch_allowed(branch, channel, distribution="main", historical=False):
    if historical and distribution == "compat" and branch == COMPAT_BRANCH:
        return channel in ("stable", "beta")
    return distribution in ("main", "compat") and channel in ("stable", "beta") and (branch == "main" or (branch == "Develop" and channel == "beta"))

def sha256(path):
    with Path(path).open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()

def apk_payload(path):
    digest = hashlib.sha256()
    with zipfile.ZipFile(path) as archive:
        names = [i.filename for i in archive.infolist() if not i.is_dir()]
        if len(names) != len(set(names)):
            raise ValueError("Duplicate APK entries")
        for name in sorted(names):
            if name.startswith(("/", "\\")) or ".." in name.replace("\\", "/").split("/"):
                raise ValueError("Unsafe APK entry")
            if SIGNATURE_ENTRY.fullmatch(name):
                continue
            encoded = name.encode("utf-8")
            digest.update(len(encoded).to_bytes(4, "big"))
            digest.update(encoded)
            digest.update(hashlib.sha256(archive.read(name)).digest())
        stamp = archive.read("assets/build-time-utc.txt").decode("ascii").strip()
        if not re.fullmatch(r"[0-9]{14}", stamp):
            raise ValueError("Invalid UTC build identity")
    return digest.hexdigest(), stamp

def apk_identity(badging):
    match = re.search(r"^package: name='([^']+)' versionCode='([0-9]+)' versionName='([^']+)'", badging, re.MULTILINE)
    if not match or match[1] != PACKAGE or not VERSION.fullmatch(match[3]):
        raise ValueError("Unexpected APK identity")
    if "application-debuggable" in badging:
        raise ValueError("Debuggable release candidate")
    minimum = re.search(r"^sdkVersion:'([0-9]+)'", badging, re.MULTILINE)
    target = re.search(r"^targetSdkVersion:'([0-9]+)'", badging, re.MULTILINE)
    if not minimum or not target or not 1 <= int(minimum[1]) <= int(target[1]) <= 10000:
        raise ValueError("Unexpected SDK identity")
    return {"package": match[1], "versionCode": int(match[2]), "version": match[3], "minSdk": int(minimum[1]), "targetSdk": int(target[1])}

def validate_manifest(value):
    allowed = {"schema", "package", "versionCode", "version", "minSdk", "targetSdk", "commit", "buildUtc", "candidate", "candidateSha256", "payloadSha256", "expectedSigner", "jvm"}
    if value.get("schema") == 2: allowed.add("planSha256")
    if value.get("schema") == 3:
        allowed.remove("jvm")
        allowed.update(("distribution", "maxSdk", "mappingSha256", "mappingPlainSha256"))
    distribution_identity(value)
    if (set(value) - allowed or type(value.get("minSdk")) is not int or type(value.get("targetSdk")) is not int
            or not 1 <= value["minSdk"] <= value["targetSdk"] <= 10000):
        raise ValueError("Unexpected public manifest fields")
    if value.get("schema") not in (1, 2, 3) or value.get("package") != PACKAGE:
        raise ValueError("Unsupported release manifest")
    if not VERSION.fullmatch(value.get("version", "")) or int(value.get("versionCode", 0)) <= 0:
        raise ValueError("Invalid release version")
    for key, length in [("commit", 40), ("candidateSha256", 64), ("payloadSha256", 64), ("expectedSigner", 64)]:
        if not re.fullmatch("[0-9a-f]{" + str(length) + "}", value.get(key, "")):
            raise ValueError("Invalid release identity: " + key)
    if value["schema"] == 2:
        if not re.fullmatch(r"[0-9a-f]{64}", value.get("planSha256", "")):
            raise ValueError("Missing verification plan identity")
        jvm = value.get("jvm", {})
        if not isinstance(jvm.get("tests"), int) or jvm["tests"] < 1 or any(jvm.get(k) != 0 for k in ("failures", "errors", "skipped")):
            raise ValueError("Invalid full JVM result")
    if {"mappingSha256", "mappingPlainSha256"} & value.keys():
        for key in ("mappingSha256", "mappingPlainSha256"):
            if not re.fullmatch(r"[0-9a-f]{64}", value.get(key, "")):
                raise ValueError("Invalid R8 mapping identity")
    name = f"StudyAssistant-{value['version']}-{value['buildUtc']}-candidate.apk"
    if value.get("candidate") != name or not re.fullmatch(r"[0-9]{14}", value.get("buildUtc", "")):
        raise ValueError("Invalid candidate filename")
    return value

def extract_candidate(data, folder):
    import io
    folder = Path(folder)
    with zipfile.ZipFile(io.BytesIO(data)) as archive:
        files = [i for i in archive.infolist() if not i.is_dir()]
        if len(files) not in (2, 3) or any('/' in i.filename or '\\' in i.filename or i.file_size > 100_000_000 for i in files):
            raise ValueError("Unexpected candidate artifact contents")
        manifest = validate_manifest(json.loads(archive.read("release-manifest.json")))
        expected = {"release-manifest.json", manifest["candidate"]}
        if "mappingSha256" in manifest:
            expected.add(MAPPING_ARTIFACT)
        if len(files) != len(expected) or {i.filename for i in files} != expected:
            raise ValueError("Artifact is not the candidate allowlist")
        apk = archive.read(manifest["candidate"])
        if hashlib.sha256(apk).hexdigest() != manifest["candidateSha256"]:
            raise ValueError("Candidate digest mismatch")
        mapping = archive.read(MAPPING_ARTIFACT) if MAPPING_ARTIFACT in expected else None
        if mapping is not None and (not mapping or hashlib.sha256(mapping).hexdigest() != manifest["mappingSha256"]):
            raise ValueError("Encrypted R8 mapping digest mismatch")
        folder.mkdir(parents=True, exist_ok=True)
        path = folder / manifest["candidate"]
        path.write_bytes(apk)
        if mapping is not None:
            (folder / MAPPING_ARTIFACT).write_bytes(mapping)
        (folder / "release-manifest.json").write_text(json.dumps(manifest, indent=2)+"\n", encoding="utf-8")
    payload, stamp = apk_payload(path)
    if (payload, stamp) != (manifest["payloadSha256"], manifest["buildUtc"]):
        raise ValueError("Candidate payload mismatch")
    if apk_distribution(path) != distribution_identity(manifest):
        raise ValueError("Candidate distribution differs from its payload")
    return manifest, path
