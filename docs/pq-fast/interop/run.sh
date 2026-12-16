#!/usr/bin/env bash
# Teku with Prysm or Lodestar on pq-orbit (orb-devnet-0), all in Docker: two geth nodes, Teku with
# validators 0-31 and the other client with validators 32-63, from one ERC-8517 mnemonic, mainnet
# preset, every fork at genesis.
#
# Usage: [PEER=prysm|lodestar] [SLOT_MS=4000] [GENESIS_DELAY=120] run.sh up | down | status
#
# Mainnet slots take 12 s, so the first finality (epoch 2) comes about 26 minutes after genesis.
# SLOT_MS shortens the slot: 4000 finalizes in about 9. The minimal preset would be faster, but
# Lodestar's minimal MAX_ORBIT_ATTESTATION_SIGNATURES_PER_BLOCK is 32, not the spec's 16.
#
# Needs build/install/teku (./gradlew installDist) and local/teku:develop (./gradlew localDocker).
# Lodestar has no published image of its pq-orbit branch: build one and pass it as LODESTAR.
set -euo pipefail
REPO=$(cd "$(dirname "$0")/../../.." && pwd)
WORK=${WORK:-$REPO/build/pq-interop}
NET=$WORK/network
NETWORK=pqinterop
GETH=${GETH:-ethpandaops/geth:hegota-devnet-0}
PRYSM_BN=${PRYSM_BN:-ethpandaops/prysm-beacon-chain:orb-devnet-0-linux-arm64}
PRYSM_VC=${PRYSM_VC:-ethpandaops/prysm-validator:orb-devnet-0}
LODESTAR=${LODESTAR:-local/lodestar:orb-devnet-0}
TEKU=${TEKU:-local/teku:develop}
PEER=${PEER:-prysm}
VALIDATORS=64
GENESIS_DELAY=${GENESIS_DELAY:-300}
SLOT_MS=${SLOT_MS:-12000}
# the default ethereum-package mnemonic
MNEMONIC="giant issue aisle success illegal bike spike question tent bar rely arctic volcano long crawl hungry vocal artwork sniff fantasy very lucky have athlete"
# the ranges every client builds the keys over: Teku's defaults, which orb-devnet-0 now
# replaces with XMSS_LEAVES=0:1048575 (each key then takes about 21 s on one core)
XMSS_LEAVES=${XMSS_LEAVES:-0:65535}
VRF_SLOTS=${VRF_SLOTS:-0:1048575}

rpc() { # url method params
  curl -s -X POST -H 'Content-Type: application/json' \
    --data "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"$2\",\"params\":$3}" "$1"
}

network_files() {
  mkdir -p "$NET"
  echo "$MNEMONIC" > "$NET/mnemonic.txt"
  openssl rand -hex 32 > "$NET/jwt.hex"
  # Teku's mainnet config with every fork at epoch 0, distinct fork versions and chain 3151908
  python3 - "$REPO/ethereum/spec/src/main/resources/tech/pegasys/teku/spec/config/configs/mainnet.yaml" "$NET" "$SLOT_MS" <<'EOF'
import re, sys
s = open(sys.argv[1]).read()
values = {
    "SLOT_DURATION_MS": sys.argv[3],
    "CONFIG_NAME": "'pq-orbit-interop'", "TERMINAL_TOTAL_DIFFICULTY": "0",
    "MIN_GENESIS_ACTIVE_VALIDATOR_COUNT": "64", "MIN_GENESIS_TIME": "0", "GENESIS_DELAY": "0",
    "GENESIS_FORK_VERSION": "0x10000038", "DEPOSIT_CHAIN_ID": "3151908",
    "DEPOSIT_NETWORK_ID": "3151908",
    "DEPOSIT_CONTRACT_ADDRESS": "0x4242424242424242424242424242424242424242",
}
for i, fork in enumerate(["ALTAIR", "BELLATRIX", "CAPELLA", "DENEB", "ELECTRA", "FULU", "GLOAS", "HEZE"]):
    values[fork + "_FORK_VERSION"] = "0x%d0000038" % (i + 2)
    values[fork + "_FORK_EPOCH"] = "0"
values["PQ_FORK_VERSION"] = "0xef000038"
values["PQ_FORK_EPOCH"] = "0"
for key, value in values.items():
    s, n = re.subn(r"(?m)^%s:.*$" % key, "%s: %s" % (key, value), s)
    assert n == 1, key
open(sys.argv[2] + "/config.yaml", "w").write(s)
# Prysm refuses keys it does not know
unknown = ["SUBNETS_PER_NODE_PQ"]
s = "".join(l for l in s.splitlines(True) if l.split(":")[0] not in unknown)
open(sys.argv[2] + "/config-prysm.yaml", "w").write(s)
EOF
}

el_genesis() { # genesis time
  # the acceptance tests' Amsterdam genesis, with chain 3151908, a 60M gas limit and no Bogota
  python3 - "$REPO/acceptance-tests/src/testFixtures/resources/besu/amsterdamGenesis.json" \
    "$NET/el-genesis.json" "$1" <<'EOF'
import json, sys
g = json.load(open(sys.argv[1]))
g["config"] = {
    "chainId": 3151908, "homesteadBlock": 0, "eip150Block": 0, "eip155Block": 0,
    "eip158Block": 0, "byzantiumBlock": 0, "constantinopleBlock": 0, "petersburgBlock": 0,
    "istanbulBlock": 0, "berlinBlock": 0, "londonBlock": 0, "mergeNetsplitBlock": 0,
    "terminalTotalDifficulty": 0, "shanghaiTime": 0, "cancunTime": 0, "pragueTime": 0,
    "osakaTime": 0, "amsterdamTime": 0,
    "depositContractAddress": "0x4242424242424242424242424242424242424242",
    "blobSchedule": {
        "cancun": {"target": 3, "max": 6, "baseFeeUpdateFraction": 3338477},
        "prague": {"target": 6, "max": 9, "baseFeeUpdateFraction": 5007716},
        "osaka": {"target": 6, "max": 9, "baseFeeUpdateFraction": 5007716},
        "amsterdam": {"target": 6, "max": 9, "baseFeeUpdateFraction": 5007716},
    },
}
g.pop("parentHash", None)
g.update({"nonce": "0x0", "extraData": "0x", "gasLimit": "0x3938700", "difficulty": "0x0",
          "baseFeePerGas": "0x3b9aca00", "timestamp": hex(int(sys.argv[3]))})
json.dump(g, open(sys.argv[2], "w"), indent=1)
EOF
}

up() {
  network_files
  docker network create --subnet 172.30.0.0/24 $NETWORK >/dev/null 2>&1 || true
  GT=$(( $(date +%s) + GENESIS_DELAY ))
  echo "$GT" > "$NET/genesis-time"
  el_genesis "$GT"
  for el in teku:10 peer:11; do
    name=${el%%:*}; ip=${el##*:}
    docker run -d --name geth-$name --network $NETWORK --ip 172.30.0.$ip \
      -v "$NET:/network" -p 85$ip:8545 --entrypoint sh $GETH -c \
      "geth init --datadir /data /network/el-genesis.json && exec geth --datadir /data \
        --networkid 3151908 --syncmode full --gcmode archive --nodiscover \
        --http --http.addr 0.0.0.0 --http.vhosts '*' --http.api eth,net,web3,admin,debug \
        --authrpc.addr 0.0.0.0 --authrpc.vhosts '*' --authrpc.jwtsecret /network/jwt.hex \
        --nat extip:172.30.0.$ip --verbosity 3" >/dev/null
  done
  for _ in $(seq 1 30); do
    if rpc http://127.0.0.1:8510 eth_blockNumber '[]' | grep -q result; then break; fi; sleep 1
  done
  ENODE=$(rpc http://127.0.0.1:8510 admin_nodeInfo '[]' | python3 -c 'import json,sys; print(json.load(sys.stdin)["result"]["enode"])')
  rpc http://127.0.0.1:8511 admin_addPeer "[\"$ENODE\"]" >/dev/null
  BLOCK=$(rpc http://127.0.0.1:8510 eth_getBlockByNumber '["0x0", false]')
  HASH=$(echo "$BLOCK" | python3 -c 'import json,sys; print(json.load(sys.stdin)["result"]["hash"])')
  GAS=$(echo "$BLOCK" | python3 -c 'import json,sys; print(int(json.load(sys.stdin)["result"]["gasLimit"], 16))')
  HASH2=$(rpc http://127.0.0.1:8511 eth_getBlockByNumber '["0x0", false]' | python3 -c 'import json,sys; print(json.load(sys.stdin)["result"]["hash"])')
  echo "EL genesis $HASH (gas limit $GAS), second EL $HASH2"
  [ "$HASH" = "$HASH2" ] || { echo "EL genesis differs"; exit 1; }

  "$REPO/build/install/teku/bin/teku" genesis mock --network="$NET/config.yaml" \
    --genesis-time=$GT --validator-count=$VALIDATORS --output-file="$NET/genesis.ssz" \
    --Xpq-mnemonic-file="$NET/mnemonic.txt" --xmss-leaves=$XMSS_LEAVES --vrf-slots=$VRF_SLOTS \
    --Xexecution-block-hash=$HASH --Xexecution-gas-limit=$GAS
  printf 'genesis validators root 0x%s\n' $(od -An -tx1 -j8 -N32 "$NET/genesis.ssz" | tr -d ' \n')

  docker run -d --name teku --network $NETWORK --ip 172.30.0.20 -v "$NET:/network" \
    -p 5051:5051 $TEKU \
    --network=/network/config.yaml --genesis-state=/network/genesis.ssz --data-path=/tmp/teku \
    --ee-endpoint=http://172.30.0.10:8551 --ee-jwt-secret-file=/network/jwt.hex \
    --Xinterop-enabled=true --Xinterop-owned-validator-start-index=0 \
    --Xinterop-owned-validator-count=32 --Xinterop-pq-mnemonic-file=/network/mnemonic.txt \
    --xmss-leaves=$XMSS_LEAVES --vrf-slots=$VRF_SLOTS \
    --p2p-port=9000 --p2p-advertised-ip=172.30.0.20 --p2p-discovery-enabled=false \
    --Xstartup-target-peer-count=0 --rest-api-enabled=true --rest-api-interface=0.0.0.0 \
    --rest-api-host-allowlist='*' --rest-api-port=5051 \
    --validators-proposer-default-fee-recipient=0x0000000000000000000000000000000000000001 \
    >/dev/null
  for _ in $(seq 1 60); do
    if curl -sf http://127.0.0.1:5051/eth/v1/node/identity >/dev/null; then break; fi; sleep 2
  done
  PEER_ID=$(curl -s http://127.0.0.1:5051/eth/v1/node/identity | python3 -c 'import json,sys; print(json.load(sys.stdin)["data"]["peer_id"])')
  echo "Teku peer $PEER_ID"

  if [ "$PEER" = lodestar ]; then
    # Lodestar reads PQ_FORK_* as its IZAR_FORK_* and ignores keys it does not know
    docker run -d --name lodestar-bn --network $NETWORK --ip 172.30.0.21 -v "$NET:/network" \
      -p 9596:9596 $LODESTAR beacon \
      --paramsFile=/network/config.yaml --genesisStateFile=/network/genesis.ssz \
      --dataDir=/tmp/lodestar --execution.urls=http://172.30.0.11:8551 --jwtSecret=/network/jwt.hex \
      --discv5=false --port=9000 --enr.ip=172.30.0.21 --targetPeers=4 --subscribeAllSubnets \
      --directPeers=/ip4/172.30.0.20/tcp/9000/p2p/$PEER_ID \
      --rest --rest.address=0.0.0.0 --rest.port=9596 --rest.namespace='*' \
      --suggestedFeeRecipient=0x0000000000000000000000000000000000000002 >/dev/null
    docker run -d --name lodestar-vc --network $NETWORK --ip 172.30.0.22 -v "$NET:/network" \
      $LODESTAR validator \
      --paramsFile=/network/config.yaml --dataDir=/tmp/lodestar-vc \
      --beaconNodes=http://172.30.0.21:9596 \
      --pq.mnemonicFile=/network/mnemonic.txt --pq.accounts=32..63 \
      --pq.xmssLeaves=$XMSS_LEAVES --pq.vrfSlots=$VRF_SLOTS --pq.initLeafRecords \
      --suggestedFeeRecipient=0x0000000000000000000000000000000000000002 >/dev/null
  else
    docker run -d --name prysm-bn --network $NETWORK --ip 172.30.0.21 -v "$NET:/network" \
      -p 3500:3500 $PRYSM_BN \
      --accept-terms-of-use --datadir=/tmp/prysm --chain-config-file=/network/config-prysm.yaml \
      --genesis-state=/network/genesis.ssz --execution-endpoint=http://172.30.0.11:8551 \
      --jwt-secret=/network/jwt.hex --no-discovery --p2p-host-ip=172.30.0.21 \
      --p2p-tcp-port=13000 --p2p-udp-port=12000 --rpc-host=0.0.0.0 --rpc-port=4000 \
      --http-host=0.0.0.0 --http-port=3500 --min-sync-peers=0 --minimum-peers-per-subnet=0 \
      --subscribe-all-subnets --suggested-fee-recipient=0x0000000000000000000000000000000000000002 \
      --peer=/ip4/172.30.0.20/tcp/9000/p2p/$PEER_ID >/dev/null
    docker run -d --name prysm-vc --network $NETWORK --ip 172.30.0.22 -v "$NET:/network" \
      $PRYSM_VC \
      --accept-terms-of-use --datadir=/tmp/prysm-vc --chain-config-file=/network/config-prysm.yaml \
      --beacon-rpc-provider=172.30.0.21:4000 --beacon-rest-api-provider=http://172.30.0.21:3500 \
      --pq-mnemonic-file=/network/mnemonic.txt --pq-accounts=32:63 --xmss-leaves=$XMSS_LEAVES \
      --vrf-slots=$VRF_SLOTS --init-signing-protection \
      --suggested-fee-recipient=0x0000000000000000000000000000000000000002 >/dev/null
  fi
  echo "genesis at $GT ($(date -r $GT 2>/dev/null || date -d @$GT))"
}

down() {
  docker rm -f teku prysm-bn prysm-vc lodestar-bn lodestar-vc geth-teku geth-peer >/dev/null 2>&1 || true
  docker network rm $NETWORK >/dev/null 2>&1 || true
}

status() {
  local port=3500
  [ "$PEER" = lodestar ] && port=9596
  for node in teku:5051 $PEER:$port; do
    local name=${node%%:*} url=http://127.0.0.1:${node##*:}
    echo "$name head: $(curl -s $url/eth/v1/beacon/headers/head | python3 -c 'import json,sys; d=json.load(sys.stdin)["data"]; print(d["header"]["message"]["slot"], d["root"])' 2>/dev/null)"
    echo "$name finalized: $(curl -s $url/eth/v1/beacon/states/head/finality_checkpoints | python3 -c 'import json,sys; d=json.load(sys.stdin)["data"]; print(d["current_justified"]["epoch"], d["finalized"]["epoch"], d["finalized"]["root"])' 2>/dev/null)"
    echo "$name peers: $(curl -s $url/eth/v1/node/peer_count | tr -d '\n')"
  done
}

"$@"
