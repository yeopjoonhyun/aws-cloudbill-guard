#!/bin/bash
# 정상으로 돌아온 시각(초)을 출력한다. 아직이면 아무것도 출력하지 않는다 (recovery-fault.sh가 적는다)
cat /run/cloudbill-healthy 2> /dev/null || true
