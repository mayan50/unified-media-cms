import { test } from '@playwright/test';
test('检查 executionGraph 解析结果', async ({ page }) => {
  const result = await page.evaluate(async () => {
    const tplRes = await fetch('http://localhost:8090/api/templates');
    const templates = await tplRes.json();
    const tpl = templates.find(t => t.name === '完整小说处理流水线');
    if (!tpl) return 'No template found';
    
    const jobRes = await fetch('http://localhost:8090/api/pipeline/jobs');
    const jobsData = await jobRes.json();
    const job = jobsData.items?.find(j => j.name === 'WebDAV小说处理-本地输出');
    if (!job) return 'No job found';
    
    return {
      graphPayload: tpl.graphPayload,
      executionGraph: job.executionGraph,
      jobStatus: job.status,
      jobError: job.errorMessage,
    };
  });
  
  console.log(`[Graph Parse] Result: ${JSON.stringify(result, null, 2)}`);
});
