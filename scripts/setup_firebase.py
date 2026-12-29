#!/usr/bin/env python3
"""
Resolves Firebase Analytics & Crashlytics dependencies from Google Maven / Maven Central,
generates google_services.xml from google-services.json, extracts AARs (jars + resources),
and produces a merged AndroidManifest.xml for non-Gradle build.sh Android projects.
"""

import json
import os
import re
import sys
import urllib.request
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

REPOS = [
    "https://dl.google.com/dl/android/maven2",
    "https://repo1.maven.org/maven2",
]

ROOT_ARTIFACTS = [
    ("com.google.firebase", "firebase-analytics", "22.1.2"),
    ("com.google.firebase", "firebase-crashlytics", "19.3.0"),
]

ANDROID_NS = "http://schemas.android.com/apk/res/android"
ET.register_namespace("android", ANDROID_NS)
ET.register_namespace("tools", "http://schemas.android.com/tools")


def fetch_bytes(url: str) -> bytes | None:
    try:
        req = urllib.request.Request(url, headers={"User-Agent": "AndroidBuildScript/1.0"})
        with urllib.request.urlopen(req, timeout=30) as resp:
            return resp.read()
    except Exception:
        return None


def download_artifact(group: str, artifact: str, version: str, ext: str, cache_dir: Path) -> Path | None:
    rel = f"{group.replace('.', '/')}/{artifact}/{version}/{artifact}-{version}.{ext}"
    dest = cache_dir / rel
    if dest.exists() and dest.stat().st_size > 0:
        return dest
    dest.parent.mkdir(parents=True, exist_ok=True)
    for repo in REPOS:
        data = fetch_bytes(f"{repo}/{rel}")
        if data:
            dest.write_bytes(data)
            return dest
    return None


def parse_version_tuple(v: str):
    parts = re.split(r"[.\-]", v)
    out = []
    for p in parts:
        if p.isdigit():
            out.append((0, int(p)))
        else:
            out.append((1, p))
    return tuple(out)


def resolve_dependencies(cache_dir: Path) -> dict[tuple[str, str], tuple[str, str]]:
    """Returns {(group, artifact): (version, packaging)}"""
    resolved: dict[tuple[str, str], tuple[str, str]] = {}
    queue = list(ROOT_ARTIFACTS)
    seen_poms: set[tuple[str, str, str]] = set()

    while queue:
        group, artifact, version = queue.pop(0)
        # Clean version ranges like [1.2.3] or [1.2.3, 2.0.0)
        version = version.strip().lstrip("[").split(",")[0].rstrip("]").rstrip(")")
        if not version or "${" in version:
            continue

        key = (group, artifact)
        if key in resolved:
            existing_ver, _ = resolved[key]
            try:
                if parse_version_tuple(version) <= parse_version_tuple(existing_ver):
                    continue
            except Exception:
                continue

        if (group, artifact, version) in seen_poms:
            continue
        seen_poms.add((group, artifact, version))

        pom_path = download_artifact(group, artifact, version, "pom", cache_dir)
        if not pom_path:
            continue

        try:
            tree = ET.parse(pom_path)
            root = tree.getroot()
        except Exception:
            continue

        ns = ""
        if root.tag.startswith("{"):
            ns = root.tag.split("}")[0] + "}"

        packaging_el = root.find(f"{ns}packaging")
        packaging = packaging_el.text.strip() if packaging_el is not None and packaging_el.text else "jar"
        resolved[key] = (version, packaging)

        # Collect properties
        props = {"project.version": version, "project.groupId": group, "project.artifactId": artifact}
        props_el = root.find(f"{ns}properties")
        if props_el is not None:
            for child in props_el:
                tag = child.tag.replace(ns, "")
                if child.text:
                    props[tag] = child.text.strip()

        deps_el = root.find(f"{ns}dependencies")
        if deps_el is not None:
            for dep in deps_el.findall(f"{ns}dependency"):
                scope_el = dep.find(f"{ns}scope")
                scope = scope_el.text.strip() if scope_el is not None and scope_el.text else "compile"
                if scope in ("test", "provided", "system"):
                    continue
                opt_el = dep.find(f"{ns}optional")
                if opt_el is not None and opt_el.text and opt_el.text.strip().lower() == "true":
                    continue
                dg = dep.findtext(f"{ns}groupId", "").strip()
                da = dep.findtext(f"{ns}artifactId", "").strip()
                dv = dep.findtext(f"{ns}version", "").strip()
                for pk, pv in props.items():
                    dv = dv.replace(f"${{{pk}}}", pv)
                if dg and da and dv and "${" not in dv:
                    # Skip kotlin stdlib / jetbrains annotations if not needed or keep pure java/android
                    if dg == "org.jetbrains.kotlin" and da.startswith("kotlin-stdlib-jdk"):
                        continue
                    queue.append((dg, da, dv))

    return resolved


def generate_google_services_xml(gs_json_path: Path, package_name: str, out_xml: Path):
    data = json.loads(gs_json_path.read_text(encoding="utf-8"))
    project_info = data.get("project_info", {})
    client = None
    for c in data.get("client", []):
        pkg = c.get("client_info", {}).get("android_client_info", {}).get("package_name")
        if pkg == package_name:
            client = c
            break
    if client is None and data.get("client"):
        client = data["client"][0]
    if client is None:
        raise RuntimeError(f"No client found in {gs_json_path} for {package_name}")

    app_id = client.get("client_info", {}).get("mobilesdk_app_id", "")
    api_keys = client.get("api_key", [])
    api_key = api_keys[0].get("current_key", "") if api_keys else ""
    project_number = project_info.get("project_number", "")
    project_id = project_info.get("project_id", "")
    storage_bucket = project_info.get("storage_bucket", "")

    lines = [
        '<?xml version="1.0" encoding="utf-8"?>',
        "<resources>",
        f'    <string name="google_app_id" translatable="false">{app_id}</string>',
        f'    <string name="google_api_key" translatable="false">{api_key}</string>',
        f'    <string name="google_crash_reporting_api_key" translatable="false">{api_key}</string>',
        f'    <string name="gcm_defaultSenderId" translatable="false">{project_number}</string>',
        f'    <string name="project_id" translatable="false">{project_id}</string>',
        f'    <string name="google_storage_bucket" translatable="false">{storage_bucket}</string>',
        "</resources>",
    ]
    out_xml.parent.mkdir(parents=True, exist_ok=True)
    out_xml.write_text("\n".join(lines) + "\n", encoding="utf-8")


def replace_placeholders(el: ET.Element, app_pkg: str):
    for k, v in list(el.attrib.items()):
        if "${applicationId}" in v:
            el.attrib[k] = v.replace("${applicationId}", app_pkg)
    for child in el:
        replace_placeholders(child, app_pkg)


def merge_manifests(base_manifest: Path, aar_manifests: list[Path], out_manifest: Path):
    base_tree = ET.parse(base_manifest)
    base_root = base_tree.getroot()
    app_pkg = base_root.attrib.get("package", "")
    base_app = base_root.find("application")

    existing_perms = {
        el.attrib.get(f"{{{ANDROID_NS}}}name")
        for el in base_root.findall("uses-permission")
    }
    existing_components = set()
    if base_app is not None:
        for child in base_app:
            name = child.attrib.get(f"{{{ANDROID_NS}}}name")
            if name:
                existing_components.add((child.tag, name))

    for mf in aar_manifests:
        try:
            t = ET.parse(mf)
            r = t.getroot()
        except Exception:
            continue
        aar_pkg = r.attrib.get("package", "")
        for perm in r.findall("uses-permission"):
            replace_placeholders(perm, app_pkg)
            pname = perm.attrib.get(f"{{{ANDROID_NS}}}name")
            if pname and pname not in existing_perms:
                existing_perms.add(pname)
                base_root.insert(0, perm)
        for perm in r.findall("permission"):
            replace_placeholders(perm, app_pkg)
            pname = perm.attrib.get(f"{{{ANDROID_NS}}}name")
            if pname and pname not in existing_perms:
                existing_perms.add(pname)
                base_root.insert(0, perm)
        aar_app = r.find("application")
        if aar_app is not None and base_app is not None:
            for comp in aar_app:
                if comp.tag in ("service", "receiver", "provider", "activity", "meta-data", "uses-library"):
                    replace_placeholders(comp, app_pkg)
                    cname = comp.attrib.get(f"{{{ANDROID_NS}}}name", "")
                    if cname.startswith(".") and aar_pkg:
                        cname = aar_pkg + cname
                        comp.attrib[f"{{{ANDROID_NS}}}name"] = cname
                    if cname and (comp.tag, cname) not in existing_components:
                        existing_components.add((comp.tag, cname))
                        base_app.append(comp)

    out_manifest.parent.mkdir(parents=True, exist_ok=True)
    base_tree.write(out_manifest, encoding="utf-8", xml_declaration=True)


def main():
    if len(sys.argv) < 4:
        print("Usage: setup_firebase.py <project_dir> <package_name> <out_dir>", file=sys.stderr)
        sys.exit(1)

    project_dir = Path(sys.argv[1]).resolve()
    package_name = sys.argv[2]
    out_dir = Path(sys.argv[3]).resolve()

    gs_json = project_dir / "google-services.json"
    if not gs_json.exists():
        print("google-services.json not found; skipping Firebase dependency setup.")
        sys.exit(0)

    cache_dir = Path.home() / ".cache" / "android-firebase-deps"
    jars_dir = out_dir / "jars"
    res_dir = out_dir / "res"
    manifests_dir = out_dir / "manifests"
    jars_dir.mkdir(parents=True, exist_ok=True)
    res_dir.mkdir(parents=True, exist_ok=True)
    manifests_dir.mkdir(parents=True, exist_ok=True)

    print("Resolving Firebase Analytics & Crashlytics dependencies...")
    resolved = resolve_dependencies(cache_dir)

    extra_packages: list[str] = []
    aar_manifests: list[Path] = []
    res_dirs: list[Path] = []

    for (group, artifact), (version, packaging) in sorted(resolved.items()):
        # Try aar first if packaging is aar, else jar
        ext = "aar" if packaging == "aar" else "jar"
        art_path = download_artifact(group, artifact, version, ext, cache_dir)
        if not art_path and ext == "aar":
            art_path = download_artifact(group, artifact, version, "jar", cache_dir)
            ext = "jar"
        if not art_path:
            continue

        safe_name = f"{group}_{artifact}_{version}".replace(".", "_")
        if ext == "jar":
            (jars_dir / f"{safe_name}.jar").write_bytes(art_path.read_bytes())
        else:
            with zipfile.ZipFile(art_path, "r") as zf:
                names = zf.namelist()
                if "classes.jar" in names:
                    (jars_dir / f"{safe_name}.jar").write_bytes(zf.read("classes.jar"))
                for n in names:
                    if n.startswith("libs/") and n.endswith(".jar"):
                        lib_name = Path(n).name
                        (jars_dir / f"{safe_name}_{lib_name}").write_bytes(zf.read(n))
                if "AndroidManifest.xml" in names:
                    mf_out = manifests_dir / f"{safe_name}_AndroidManifest.xml"
                    mf_out.write_bytes(zf.read("AndroidManifest.xml"))
                    aar_manifests.append(mf_out)
                    try:
                        pkg = ET.parse(mf_out).getroot().attrib.get("package", "")
                        if pkg and pkg != package_name and pkg not in extra_packages:
                            extra_packages.append(pkg)
                    except Exception:
                        pass
                has_res = any(n.startswith("res/") and not n.endswith("/") for n in names)
                if has_res:
                    r_out = res_dir / safe_name
                    r_out.mkdir(parents=True, exist_ok=True)
                    for n in names:
                        if n.startswith("res/") and not n.endswith("/"):
                            rel_r = n[len("res/"):]
                            target = r_out / rel_r
                            target.parent.mkdir(parents=True, exist_ok=True)
                            target.write_bytes(zf.read(n))
                    res_dirs.append(r_out)

    # Generate google_services.xml
    gs_res_dir = res_dir / "google_services"
    generate_google_services_xml(gs_json, package_name, gs_res_dir / "values" / "google_services.xml")
    res_dirs.append(gs_res_dir)

    # Merge AndroidManifest.xml
    merge_manifests(project_dir / "AndroidManifest.xml", aar_manifests, out_dir / "AndroidManifest.xml")

    # Write metadata for build.sh
    (out_dir / "extra_packages.txt").write_text(":".join(extra_packages), encoding="utf-8")
    (out_dir / "res_dirs.txt").write_text("\n".join(str(p) for p in res_dirs), encoding="utf-8")
    print(f"Firebase setup ready: {len(list(jars_dir.glob('*.jar')))} JARs, {len(res_dirs)} resource dirs.")


if __name__ == "__main__":
    main()
