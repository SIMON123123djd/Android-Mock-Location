from pathlib import Path
import plistlib
def edit(path, fn):
    p=Path(path)
    s=p.read_text()
    t=fn(s)
    assert s!=t, path
    p.write_text(t)
def project(s):
    s=s[:s.index('  LocSimTunnel:\n')]+s[s.index('schemes:\n'):]
    return '\n'.join(l for l in s.splitlines() if '- target: LocSim' not in l and 'CODE_SIGN_ENTITLEMENTS' not in l).replace('com.rockykln.locsim','dev.simon.locsim.local')+'\n'
edit('project.yml',project)
Path('LocSim/LocSim.entitlements').unlink()
edit('LocSim/Session/SimulationSession.swift',lambda s:s.replace('let silent = await tunnel.startsWithoutPrompt()\n        return !silent','return false'))
edit('LocSim/Device/LoopbackTunnel.swift',lambda s:s[:s.index('@preconcurrency')]+'''// External VPN only. Never install, take over or stop a VPN.
@MainActor
final class LoopbackTunnel {
    var allowTakeover = false
    var allowCreate = false
    var onDrop: ((Bool) -> Void)?
    var log: ((String) -> Void)?
    private(set) var startCount = 0
    private(set) var usingOtherVPN = false

    private var ready: Bool {
        LoopbackRoute.resolve(localAddress: RouteProbe.localAddress(toward: TunnelAddress.peer),
                              interfaces: RouteProbe.interfaceAddresses(), ownRunning: false) == .otherVPN
    }

    func startsWithoutPrompt() async -> Bool { ready }

    func start() async throws {
        startCount += 1
        usingOtherVPN = ready
        guard usingOtherVPN else {
            throw DeviceError(.localTunnel, "Connect LocalDevVPN and turn off conflicting VPNs, then retry.")
        }
        log?("Using external loopback VPN")
    }

    func stopLeftover(since token: Int) async {
        if startCount == token { await stop() }
    }

    func stop() async { usingOtherVPN = false }

    func beat(force: Bool = false) {
        if usingOtherVPN && !ready {
            usingOtherVPN = false
            onDrop?(false)
        }
    }
}
''')
assert 'LocSimTunnel' not in Path('project.yml').read_text()
assert 'LocSimWidgets' not in Path('project.yml').read_text()
edit('.github/actions/prepare-ios/action.yml',lambda s:s.replace('    shell: bash','    working-directory: src\n    shell: bash'))

