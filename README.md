# MC6 — Distributed Systems Assignment 2 (Java RMI MD5 Search)

## Project Overview
A distributed, multithreaded MD5 brute-force password search system built with **Java RMI** for **TMT4703 Distributed Systems (Assignment 2)**. It extends Assignment 1 across one or two RMI search servers with static workload partitioning, distributed cancellation, timeout protection, and partial-failure handling.

## Group Members & Contributions

| Member | Matric No | Primary Lead Role | Key Lead Contributions |
| :--- | :---: | :--- | :--- |
| **Muhamad Syazmi Rafizee Bin Rasid** | 84630 | Data Analyst (Metrics, Charts, Q1 & Q2) | Mean/SD, speedup, efficiency, overhead & throughput; Q1 & Q2 analysis |
| **Nafisah Amani Shahrin Shah** | 97616 | Client, Coordinator & Fault Tolerance Lead | CLI validation, static partitioning, distributed cancellation, timeout & error handling |
| **Muhammad Luqman Bin Fahmi Affandi** | 99959 | Architect (Diagrams, Q3) & Submission Lead | Architecture diagram, flowchart, Q3, slides, video editing & master XLSX compilation |
| **Nazmizan Bin Jeruis** | 10080 | RMI Server & Worker Lead | Java RMI interfaces, `SearchServer` JVM (1–10 threads), local MD5 search & safe cancellation |
| **Nurul Adriana Affendy** | 100613 | Deployment & Experiments Lead | Configs A/B/C setup, hardware/network specs, verification & failure demos |

**Shared Responsibilities (All 5 Members):** Coding & integration, running verification tests and benchmarks across Configs A–C, and presenting in the ≤15-minute video.

## Project Structure (`src/`)
* `Coordinator.java` — CLI client, input validation, static partitioning, RMI coordination, timeout & cancellation handling
* `SearchService.java` — Java RMI remote interface
* `SearchServer.java` / `SearchServerImpl.java` — RMI search server JVM and remote object implementation (`SearchService_S0`, `SearchService_S1`)
* `SearchTask.java`, `SearchRange.java`, `SearchResult.java`, `SearchWorker.java` — Task definitions, range slices, result reporting, and worker threads
* `MD5Search.java` / `MD5Crack.java` — MD5 brute-force hashing logic

## Prerequisites
* **Java JDK** (matching version across all hosts for Config C)
* **TCP port `1099`** (and **`1100`** for Config B) open through the local firewall
* Same LAN / reachable IP addresses between hosts for Config C

## Compilation
Navigate to the `src` folder and compile all Java source files:
```bash
cd src
javac *.java