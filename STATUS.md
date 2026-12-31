# Development notes

GitHub records December 30, 2026 (UTC) as the creation date of this repository. Earlier commit dates include reconstructed milestones and cannot establish the original development timeline.

Earlier work logs refer to “Agent 2.” The [documentation change](https://github.com/MohitDesabathina/stocksync/commit/8f6fe22fb936ca1c29b2050a69c9bfca3be649e8) preserves the original wording in its diff. That label does not identify the author of individual code changes.

OpenAI Codex assisted with documentation and CI configuration. See the [workflow](.github/workflows/ci.yml) for the checks it runs and [GitHub Actions](https://github.com/MohitDesabathina/stocksync/actions/workflows/ci.yml) for results by commit. The [benchmark notes](BENCHMARK.md) describe the available measurements.

## Historical log

The entries below retain the original build notes. Pending tasks, local paths and packaging results reflect those runs. Some referenced files are outside this repository. Follow the [README](README.md) for current instructions.

# IMPLEMENTING | New app. Approval row inspected. Next verify core workflow.
Resolved relative copy path, verified baseline cache and built Maven package -DskipTests exit 0 8.808s evidence/bootstrap.log. Added service, API and tests. Next full Maven verify.
Corrected Lettuce timeout API after compilation failure evidence/full.log. Maven -B -ntp -Dfull=true verify exit 0 6/6 41.667s evidence/full2.log. OSV 172 JARs 3 flags. Next restart with queued events.
setup.bat online isolated .runtime/online-a7766/online.log exit 0 54.940s 524 entries. Offline setup exit 0. cache-test.ps1 rejected missing and modified copies. probe.ps1 -Capture target 35.280s and 36.727s exit 0. Verified restart with 4 pending, drained and checked all replicas. Visually inspected light and dark. Strengthened snapshot read consistency. Next clean release.
 
## VERIFYING | independent audit pending
Fast 5 enabled passed. Full 6 passed. Both run.bat launches preserved 2 holds and 4 undelivered snapshots, then all replicas synchronized. node ../../.tools-reverse/keyboard30.cjs exit 0 evidence/key.log. Both themes inspected. ZIP entries verified.
Windows Lite via pwsh -NoProfile -File release.ps1 in .release/5867134/Test é. Live STATUS updated after packaging. See FAANG-REVIEW-DRAFT.md for limitations.
setup .\setup.bat offline exit=0 seconds=32.9154384
fast .\verify.bat fast exit=0 seconds=43.4327748
full .\verify.bat full exit=0 seconds=32.2252465
launcher powershell -NoProfile -ExecutionPolicy Bypass -File probe.ps1 -Capture target exit=0 seconds=64.8086662
Both ZIPs SHA-256 B8A115C65D183FA443925C9317C4BD6AD87AEB8C11288605FA3929F3BD02E9AB
Unchanged source manifest SHA-256 B15C41AB7245EBA59723B4FCE57B40B7AE64AC9076001523C07902BAA99F3F0E
The original ZIPs and TRANSFER.sha256 predate these changes.
