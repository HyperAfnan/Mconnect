import QtQuick
import Quickshell.Io

Process {
    id: proc

    property string actionLabel: ""
    property string stdoutText: ""
    property string stderrText: ""
    property string pendingStdin: ""

    signal succeeded(string stdoutText)
    signal failed(string actionLabel, string stderrText, int exitCode)

    running: false
    stdinEnabled: false

    stdout: SplitParser {
        onRead: line => {
            proc.stdoutText += line + "\n";
        }
    }

    stderr: SplitParser {
        onRead: line => {
            proc.stderrText += line + "\n";
        }
    }

    function run(args, stdinData) {
        if (proc.running) return false;
        proc.stdoutText = "";
        proc.stderrText = "";
        proc.pendingStdin = (stdinData !== undefined && stdinData !== null) ? String(stdinData) : "";
        proc.stdinEnabled = proc.pendingStdin.length > 0;
        proc.command = args;
        proc.running = true;
        return true;
    }

    onRunningChanged: {
        if (proc.running && proc.pendingStdin.length > 0) {
            const payload = proc.pendingStdin;
            proc.pendingStdin = "";
            proc.write(payload);
        }
    }

    onExited: exitCode => {
        const out = proc.stdoutText;
        const err = proc.stderrText;
        proc.stdoutText = "";
        proc.stderrText = "";
        proc.pendingStdin = "";
        proc.stdinEnabled = false;
        if (exitCode === 0) {
            proc.succeeded(out);
        } else {
            proc.failed(proc.actionLabel || "Command", err, exitCode);
        }
    }
}
