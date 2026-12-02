import json
import sys

with open(sys.argv[1]) as file:
    r = json.load(file)

profile = r['profile']
assert r['active_possible'] == 0
assert r['cleanup_unconfirmed'] == 0
assert r['allocated_total'] == r['deleted_confirmed']
assert r['active_peak'] <= 2
assert r['actual_rate_datagrams_s'] <= 20
assert r['sent_datagrams'] <= 1000
assert r['operations_datagrams'] <= 900
assert r['cleanup_datagrams'] <= 100
assert r['observation_s'] <= 110
assert r['invalid'] == 0
assert r['echo_mismatch'] == 0
assert r['echo_timeout'] == 0
assert r['echo_duplicate'] == 0
assert r['echo_sent'] == r['echo_verified']
assert r['payload_bytes_sent'] == r['payload_bytes_verified']
assert r['latency_n'] == r['echo_verified']
if profile == 'stop':
    assert r['cycles_cancelled'] == 1 and r['stop'] == 'controlled_timeout'
    assert r['echo_verified'] == 1
else:
    cycles, echo = {'smoke': (2, 6), 'stable': (1, 50), 'churn': (10, 50)}[profile]
    assert r['cycles_success'] == cycles
    assert r['echo_verified'] == echo
    assert r['allocated_total'] == cycles * 2
print('Report checks passed:', profile)
