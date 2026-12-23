"""Downloads mods for the smoke test from Modrinth, including the mods they need.

Usage: download_mods.py [--fabric <minecraft version>] <folder> <mod>...
Without --fabric, it looks for mods for NeoForge 1.21.1.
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
# Comes with the test already.
FABRIC_API = ("fabric-api", "P7dR8mSH")

minecraft = "1.21.1"
loader = "neoforge"


def fetch(url):
    with urllib.request.urlopen(urllib.request.Request(url, headers=HEADERS)) as response:
        return response.read()


def newest(project, kind):
    query = urllib.parse.urlencode({"loaders": json.dumps([kind]), "game_versions": json.dumps([minecraft])})
    versions = json.loads(fetch(f"{API}/project/{project}/version?{query}"))
    return versions[0] if versions else None


def add_mod_info(path, project):
    """Lets the game load a data pack like a mod, so it is active on the create world screen."""
    mod_id = project.replace("-", "_")
    with zipfile.ZipFile(path, "a") as pack:
        if loader == "fabric":
            pack.writestr("fabric.mod.json", json.dumps({"schemaVersion": 1, "id": mod_id, "version": "1", "name": project}))
            return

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
    if project in done or project in FABRIC_API:
        return
    done.add(project)

    if project.startswith("curse:"):
        _, name, number, file = project.split(":")
        (folder / f"{name}.jar").write_bytes(fetch(f"https://cursemaven.com/curse/maven/{name}-{number}/{file}/{name}-{number}-{file}.jar"))
        print(f"{name} {file} (CurseForge)")
        return

    version = newest(project, loader)
    is_data_pack = version is None
    if is_data_pack:
        version = newest(project, "datapack")
    if version is None:
        sys.exit(f"{project} has no version for {minecraft}")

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
    global minecraft, loader
    arguments = sys.argv[1:]
    if arguments[0] == "--fabric":
        loader = "fabric"
        minecraft = arguments[1]
        arguments = arguments[2:]
    folder = pathlib.Path(arguments[0])
    folder.mkdir(parents=True, exist_ok=True)
    done = set()
    for project in arguments[1:]:
        download(project, folder, done)


main()
