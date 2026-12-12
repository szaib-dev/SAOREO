"""Opt-in native call test; changes only a rooted emulator's network, never the VPS.

Build/install the app and androidTest APK first. Supply a test room access key on stdin.
The test creates temporary guest rooms and removes its emulator loss rule on exit.
"""
import argparse
import pathlib
import re
import shlex
import subprocess
import sys
import threading


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--adb', required=True)
    parser.add_argument('--serial', default='emulator-5582')
    parser.add_argument('--mode', choices=('direct', 'relay', 'weak'), required=True)
    parser.add_argument('--output', type=pathlib.Path, required=True)
    parser.add_argument('--turn-host', default='193.181.223.127')
    args = parser.parse_args()
    if not args.serial.startswith('emulator-'):
        parser.error('Network shaping is restricted to an emulator.')
    key = sys.stdin.readline().strip()
    if not key:
        parser.error('Provide the test access key on stdin.')

    def adb(*command, check=True):
        result = subprocess.run([args.adb, '-s', args.serial, *command],
                                capture_output=True, text=True, timeout=25)
        if check and (result.returncode or 'KO:' in result.stdout):
            # Never print the instrumentation command, which contains the key.
            raise RuntimeError((result.stdout + result.stderr).replace(key, '[redacted]'))
        return result.stdout

    chain = 'SAOREO_CALL_TEST'
    jump = ('OUTPUT', '-p', 'udp', '-d', args.turn_host, '-j', chain)
    logs = []
    errors = []
    weak = args.mode == 'weak'
    process = None
    logcat = None
    attached = False
    created = False
    collector = None
    output = ''
    try:
        adb('emu', 'network', 'speed', 'full')
        adb('emu', 'network', 'delay', 'none')
        if weak:
            if adb('shell', 'id', '-u').strip() != '0':
                raise RuntimeError('Run adb root on the test emulator first.')
            adb('shell', 'iptables', '-N', chain)
            created = True
            adb('shell', 'iptables', '-A', *jump)
            attached = True
        adb('logcat', '-c')
        logcat = subprocess.Popen([args.adb, '-s', args.serial, 'logcat', '-v', 'brief',
                                   '-s', 'SAOREO_TEST:I', 'AndroidRuntime:E'],
                                  stdout=subprocess.PIPE, text=True, encoding='utf-8', errors='replace')

        def collect():
            for line in logcat.stdout:
                logs.append(line)
                if 'BANDWIDTH_STAGE ' not in line:
                    continue
                stage = line.rsplit('BANDWIDTH_STAGE ', 1)[1].strip()
                try:
                    if stage == 'WEAK':
                        adb('emu', 'network', 'speed', '512:512')
                        adb('emu', 'network', 'delay', '80:120')
                    elif stage == 'LOSS':
                        adb('emu', 'network', 'speed', 'full')
                        adb('emu', 'network', 'delay', 'none')
                        adb('shell', 'iptables', '-A', chain, '-m', 'statistic',
                            '--mode', 'random', '--probability', '0.05', '-j', 'DROP')
                    else:
                        adb('emu', 'network', 'speed', 'full')
                        adb('emu', 'network', 'delay', 'none')
                        if created:
                            if stage == 'RECOVERED':
                                logs.append('HOST_LOSS_COUNTERS\n' + adb('shell', 'iptables', '-L', chain, '-v', '-n', '-x'))
                            adb('shell', 'iptables', '-F', chain)
                    logs.append('HOST_NETWORK ' + stage + '\n')
                    logs.append(adb('emu', 'network', 'status'))
                    print('Emulator network:', stage, flush=True)
                except Exception as error:
                    errors.append(str(error))

        collector = threading.Thread(target=collect, daemon=True)
        collector.start()
        remote_command = ['am', 'instrument', '--user', '0', '-w', '-r',
                   '-e', 'class', 'com.codetic.saoreo.TogetherAcceptanceTest',
                   '-e', 'togetherKey', key, '-e', 'callOnly', 'true',
                   '-e', 'directCall', str(args.mode == 'direct').lower(),
                   '-e', 'expectedRoute', 'Direct P2P' if args.mode == 'direct' else 'TURN relay',
                   '-e', 'holdCallMs', '0' if weak else '35000']
        if weak:
            remote_command += ['-e', 'exerciseBandwidth', 'true', '-e', 'exerciseOutage', 'true']
        remote_command += ['com.codetic.saoreo.test/androidx.test.runner.AndroidJUnitRunner']
        command = [args.adb, '-s', args.serial, 'shell', shlex.join(remote_command)]
        process = subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                   text=True, encoding='utf-8', errors='replace')
        try:
            output, _ = process.communicate(timeout=330 if weak else 150)
        except subprocess.TimeoutExpired:
            raise RuntimeError('Native call test timed out; inspect the saved log.') from None
        logcat.terminate()
        collector.join(timeout=5)
        args.output.write_text(output.replace(key, '[redacted]') + '\n' + ''.join(logs), encoding='utf-8')
        print(output[-2500:].replace(key, '[redacted]'))
        if 'OK (1 test)' not in output or errors:
            raise RuntimeError('Call or network-shaping test failed: ' + '; '.join(errors))
        peer = None
        events = {'A': set(), 'B': set()}
        for line in logs:
            heading = re.search(r'\b([AB]): Camera capture:', line)
            if heading:
                peer = heading.group(1)
            event = re.search(r'\b(\d+)ms ([A-Z_]+)\b', line)
            if peer is not None and event:
                events[peer].add((int(event.group(1)), event.group(2)))
        for peer, samples in events.items():
            ready = min((time for time, event in samples if event == 'MEDIA_CONNECTED'), default=None)
            if ready is None:
                raise RuntimeError('Missing initial-media evidence for peer ' + peer)
            premature = [(time, event) for time, event in samples if time < ready and event in (
                'VIDEO_SENDER_REFRESH', 'REMOTE_VIDEO_REFRESH_REQUESTED', 'REMOTE_CAMERA_RESTART_REQUESTED')]
            if premature:
                raise RuntimeError('Video recovery ran before initial media: ' + str(premature))
        logs.append('NO_PREMATURE_VIDEO_RECOVERY A B\n')
        persisted = adb('shell', 'run-as', 'com.codetic.saoreo', 'cat',
                        'shared_prefs/saoreo_call_diagnostics.xml')
        route = 'Direct P2P' if args.mode == 'direct' else 'TURN relay'
        if 'Route: ' + route not in persisted:
            raise RuntimeError('Call diagnostics did not retain the selected route after hang-up.')
        logs.append('PERSISTED_REPORT_HAS_ROUTE ' + route + '\n')
        if weak:
            text = ''.join(logs)
            for stage in ('HEALTHY', 'WEAK', 'LOSS', 'RECOVERED'):
                if 'HOST_NETWORK ' + stage not in text or 'BANDWIDTH_PASS ' + stage not in text:
                    raise RuntimeError('Missing network stage: ' + stage)
            if 'HOST_LOSS_COUNTERS' not in text:
                raise RuntimeError('Missing packet-loss verification.')
            if not re.search(r'^\s*[1-9]\d*\s+\d+\s+DROP\s', text, re.MULTILINE):
                raise RuntimeError('Packet-loss rule did not drop any packets.')
    finally:
        if process is not None and process.poll() is None:
            process.kill()
        if logcat is not None and logcat.poll() is None:
            logcat.terminate()
        if collector is not None:
            collector.join(timeout=5)
        args.output.write_text(output.replace(key, '[redacted]') + '\n' + ''.join(logs), encoding='utf-8')
        adb('emu', 'network', 'speed', 'full', check=False)
        adb('emu', 'network', 'delay', 'none', check=False)
        adb('shell', 'cmd', 'connectivity', 'airplane-mode', 'disable', check=False)
        if attached:
            adb('shell', 'iptables', '-D', *jump, check=False)
        if created:
            adb('shell', 'iptables', '-F', chain, check=False)
            adb('shell', 'iptables', '-X', chain, check=False)


if __name__ == '__main__':
    main()
