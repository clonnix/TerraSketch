"""Downloads mods for the smoke test from Modrinth, including the mods they need.

Usage: download_mods.py <folder> <mod>...
Mods that are only on CurseForge are written as curse:<name>:<project number>:<file number>.
"""
import json
import pathlib
import sys
import urllib.parse
import urllib.request
import zipfile

API = "https://api.modrinth.com/v2"
HEADERS = {"User-Agent": "clonnix/TerraSketch smoke test"}
MINECRAFT = "1.21.1"


def fetch(url):
    with urllib.request.urlopen(urllib.request.Request(url, headers=HEADERS)) as response:
        return response.read()


def newest(project, loader):
    query = urllib.parse.urlencode({"loaders": json.dumps([loader]), "game_versions": json.dumps([MINECRAFT])})
    versions = json.loads(fetch(f"{API}/project/{project}/version?{query}"))
    return versions[0] if versions else None


def add_mod_info(path, project):
    """Lets the game load a data pack like a mod, so it is active on the create world screen."""
    mod_id = project.replace("-", "_")
    with zipfile.ZipFile(path, "a") as pack:
        pack.writestr("META-INF/neoforge.mods.toml", f"""
modLoader = "lowcodefml"
loaderVersion = "[1,)"
license = "See the original data pack"

[[mods]]
modId = "{mod_id}"
version = "1"
displayName = "{project}"
""")


def download(project, folder, done):
    if project in done:
        return
    done.add(project)

    if project.startswith("curse:"):
        _, name, number, file = project.split(":")
        (folder / f"{name}.jar").write_bytes(fetch(f"https://cursemaven.com/curse/maven/{name}-{number}/{file}/{name}-{number}-{file}.jar"))
        print(f"{name} {file} (CurseForge)")
        return

    version = newest(project, "neoforge")
    is_data_pack = version is None
    if is_data_pack:
        version = newest(project, "datapack")
    if version is None:
        sys.exit(f"{project} has no version for {MINECRAFT}")

    file = next((file for file in version["files"] if file["primary"]), version["files"][0])
    path = folder / (pathlib.Path(file["filename"]).stem + ".jar")
    path.write_bytes(fetch(file["url"]))
    if is_data_pack:
        add_mod_info(path, project)
    print(f"{project} {version['version_number']}" + (" (data pack)" if is_data_pack else ""))

    for dependency in version["dependencies"]:
        if dependency["dependency_type"] == "required" and dependency["project_id"]:
            download(dependency["project_id"], folder, done)


def main():
    folder = pathlib.Path(sys.argv[1])
    folder.mkdir(parents=True, exist_ok=True)
    done = set()
    for project in sys.argv[2:]:
        download(project, folder, done)


main()
