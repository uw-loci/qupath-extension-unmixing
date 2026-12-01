# A stand-in for Appose's python_worker for WorkerPoolTest. Same line protocol
# as fake_appose_worker.py (the shared copy, which has no long-running mode);
# this one is not shared between repos.
#
# Behavior is chosen by a "#fake: <mode> [args]" line in the task script:
#   complete                     COMPLETION with outputs {pid}
#   rendezvous <dir> <me> <you>  creates <dir>/<me>, then waits up to 20 s for
#                                <dir>/<you>; COMPLETION {pid} or FAILURE when
#                                the other task never arrived (i.e. the two
#                                tasks did not run at the same time)
#   hold                         LAUNCH, UPDATE, then never answers (until killed)
import json
import os
import sys
import time


def respond(uuid, response_type, **extra):
    message = {"task": uuid, "responseType": response_type}
    message.update(extra)
    print(json.dumps(message), flush=True)


for raw in sys.stdin:
    line = raw.strip()
    if not line:
        break
    request = json.loads(line)
    if request.get("requestType") != "EXECUTE":
        continue
    uuid = request["task"]
    args = ["complete"]
    for script_line in (request.get("script") or "").splitlines():
        if script_line.startswith("#fake:"):
            args = script_line[len("#fake:") :].split()

    respond(uuid, "LAUNCH")
    respond(uuid, "UPDATE", message="working", current=0, maximum=1)
    mode = args[0]
    if mode == "rendezvous":
        folder, me, you = args[1], args[2], args[3]
        open(os.path.join(folder, me), "w").close()
        deadline = time.monotonic() + 20
        while not os.path.exists(os.path.join(folder, you)):
            if time.monotonic() > deadline:
                break
            time.sleep(0.02)
        else:
            respond(uuid, "COMPLETION", outputs={"pid": os.getpid()})
            continue
        respond(uuid, "FAILURE", error="the other task never ran alongside this one")
        continue
    if mode == "hold":
        while True:
            time.sleep(1)
    respond(uuid, "COMPLETION", outputs={"pid": os.getpid()})
