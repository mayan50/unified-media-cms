/** Current directory wins space; every ancestor remains reachable in the overflow menu. */
export function hiddenBreadcrumbIndexes(widths: readonly number[], available: number, rootWidth: number, overflowWidth: number, separatorAndGaps: number): number[] {
  if(available<=0||widths.length<=1)return []
  const total=rootWidth+widths.reduce((sum,width)=>sum+width,0)+widths.length*separatorAndGaps
  if(total<=available)return []
  let remaining=total+overflowWidth+separatorAndGaps
  const hidden:number[]=[]
  for(let index=0;index<widths.length-1;index++){
    hidden.push(index);remaining-=widths[index]!+separatorAndGaps
    if(remaining<=available)break
  }
  return hidden
}
