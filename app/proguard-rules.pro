# WorkManager persists the worker's class name for downloads across app restarts.
-keep class org.classicmac.app.catalog.DiskDownloadWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
