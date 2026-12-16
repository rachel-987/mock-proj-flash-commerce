# JVM profiling helpers

Use existing performance/start-app.ps1 for baseline/tuned settings and performance/run-load.ps1 for workload. Locate the correct JVM with `jcmd -l`, then run from project root:

```powershell
.\profiling\profile.ps1 -JavaPid 12345 -Seconds 90 -Mode baseline
# Run the matching k6 workload in another terminal.
.\profiling\analyze-profile.ps1 -Recording 'path-to-completed-recording.jfr'
```

The JVM writes the recording when duration ends. The second script exports a JFR event summary and selected GC/CPU events. It does not create flame graphs; retain existing flame graphs and their methodology in the performance report. Do not compare unmatched workloads or infer memory leaks from a short recording.
