import { test } from '@playwright/test';
test('存储节点卡片 - 详细交互检查', async ({ page }) => {
  await page.goto('http://localhost:5173/settings/storage');
  await page.waitForTimeout(3000);
  
  // 检查每个存储节点卡片的交互元素
  const cardInfo = await page.evaluate(() => {
    const cards = document.querySelectorAll('[class*="storage-card"], [class*="card"]');
    const results: any[] = [];
    cards.forEach((card, i) => {
      const text = card.textContent?.trim() || '';
      if (text.includes('存储容量') || text.includes('LOCAL') || text.includes('WEBDAV') || text.includes('MINIO')) {
        const buttons = card.querySelectorAll('button');
        const links = card.querySelectorAll('a');
        const btnTexts: string[] = [];
        buttons.forEach(b => btnTexts.push(b.textContent?.trim() || b.getAttribute('aria-label') || ''));
        const linkTexts: string[] = [];
        links.forEach(l => linkTexts.push(l.textContent?.trim() || l.getAttribute('href') || ''));
        
        results.push({
          index: i,
          cardTitle: text.substring(0, 50),
          buttons: btnTexts.filter(t => t),
          links: linkTexts.filter(t => t),
          className: card.className.substring(0, 100),
        });
      }
    });
    return results;
  });
  
  console.log('[Storage Cards] Card interactions:');
  cardInfo.forEach(c => {
    console.log(`  Card ${c.index}: ${c.cardTitle}`);
    console.log(`    Buttons: ${JSON.stringify(c.buttons)}`);
    console.log(`    Links: ${JSON.stringify(c.links)}`);
  });
  
  // 也检查页面上所有按钮
  const allButtons = await page.evaluate(() => {
    const btns = document.querySelectorAll('button');
    return Array.from(btns).map(b => ({
      text: b.textContent?.trim() || '',
      ariaLabel: b.getAttribute('aria-label') || '',
      icon: b.querySelector('.v-icon')?.textContent || '',
    })).filter(b => b.text || b.ariaLabel || b.icon);
  });
  
  console.log('\n[Storage] All interactive buttons:');
  allButtons.forEach(b => {
    if (b.text && b.text.length < 30) console.log(`  "${b.text}" (icon: ${b.icon}, aria: ${b.ariaLabel})`);
  });
});
