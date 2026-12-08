export const automaticCronPresets=[['fiveMinutes','0 */5 * * * *'],['hourly','0 0 * * * *'],['daily','0 0 2 * * *'],['weekdays','0 0 9 * * MON-FRI'],['weekly','0 0 2 * * MON'],['monthly','0 0 2 1 * *']] as const
export function calendarCronTime(expression:string):string|null {
 const parts=expression.trim().split(/\s+/)
 if(parts.length!==6||parts[0]!=='0'||!/^\d+$/.test(parts[1]??'')||!/^\d+$/.test(parts[2]??''))return null
 if(Number(parts[1])>59||Number(parts[2])>23||!['* * *','* * MON-FRI','* * MON','1 * *'].includes(parts.slice(3).join(' ')))return null
 return `${String(Number(parts[2])).padStart(2,'0')}:${String(Number(parts[1])).padStart(2,'0')}`
}
