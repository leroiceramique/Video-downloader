// GET /api/job/[id] — حالة المهمة | DELETE — إلغاؤها
import { NextRequest, NextResponse } from "next/server";
import { getJob, cancelJob } from "@/lib/queue";

export async function GET(
  _req: NextRequest,
  { params }: { params: { id: string } }
) {
  const job = getJob(params.id);
  if (!job) {
    return NextResponse.json({ ok: false, error: "المهمة غير موجودة" }, { status: 404 });
  }
  return NextResponse.json({
    ok: true,
    job: {
      id: job.id,
      status: job.status,
      progress: job.progress,
      speedText: job.speedText,
      etaText: job.etaText,
      position: job.position,
      title: job.title,
      formatLabel: job.formatLabel,
      kind: job.kind,
      sizeBytes: job.sizeBytes,
      fileName: job.fileName,
      error: job.error,
    },
  });
}

export async function DELETE(
  _req: NextRequest,
  { params }: { params: { id: string } }
) {
  const ok = cancelJob(params.id);
  return NextResponse.json({ ok });
}
